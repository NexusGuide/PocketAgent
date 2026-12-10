package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.ProviderType
import kotlinx.serialization.json.*

/**
 * What the agent may ask the user to connect with the `request_connection` tool. The secret itself is typed
 * into a secure sheet, saved encrypted and tested; the chat and the model only ever see the result text.
 */
enum class ConnectionKind(val key: String, val provider: ProviderType? = null) {
    OPENAI("openai", ProviderType.OPENAI), ANTHROPIC("anthropic", ProviderType.ANTHROPIC), GEMINI("gemini", ProviderType.GEMINI),
    OPENROUTER("openrouter", ProviderType.OPENROUTER), DEEPSEEK("deepseek", ProviderType.DEEPSEEK), GROQ("groq", ProviderType.GROQ),
    GITHUB("github"), MCP("mcp"), SECRET("secret");

    val label: String get() = provider?.label ?: when (this) { GITHUB -> "GitHub"; MCP -> "MCP"; else -> "Secret" }

    companion object {
        fun of(k: String?): ConnectionKind? = entries.firstOrNull { it.key.equals(k?.trim(), true) }
        val keys = entries.map { it.key }
    }
}

/** Parsed `request_connection` arguments (as stored in the tool message's toolArgs; never contains a secret). */
data class ConnectionRequest(val kind: ConnectionKind, val name: String?, val reason: String?) {
    companion object {
        private val NAME_RE = Regex("^[A-Za-z0-9_.-]{1,64}$")

        /** Returns the request or an error text for the model. */
        fun parse(argsJson: String?): Pair<ConnectionRequest?, String?> {
            val a = runCatching { AppJson.parseToJsonElement(argsJson?.ifBlank { "{}" } ?: "{}").jsonObject }.getOrNull()
                ?: return null to "Invalid JSON arguments"
            fun s(k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim()?.ifBlank { null }
            val kind = ConnectionKind.of(s("kind")) ?: return null to "kind must be one of: ${ConnectionKind.keys.joinToString()}"
            val name = s("name")
            if (kind == ConnectionKind.SECRET && (name == null || !NAME_RE.matches(name)))
                return null to "kind=secret needs name (letters, digits, _ . -), e.g. STRIPE_KEY"
            if (kind == ConnectionKind.MCP && name == null) return null to "kind=mcp needs name = the MCP server name"
            return ConnectionRequest(kind, name, s("reason")?.take(300)) to null
        }
    }
}

/** Removes secret values from text that is about to be stored in the chat or sent to a model. */
object SecretRedactor {
    const val MASK = "••••"
    private const val MIN_LEN = 6

    /** Well-known credential shapes, masked even when the value is not (yet) a saved secret. */
    private val patterns = listOf(
        Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}\\b"),
        Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}\\b"),
        Regex("\\bsk-(?:ant-|proj-|or-v1-)?[A-Za-z0-9_-]{16,}\\b"),
        Regex("\\bgsk_[A-Za-z0-9]{20,}\\b"),
        Regex("\\bAIza[0-9A-Za-z_-]{30,}\\b"),
    )

    fun redact(text: String, secrets: Collection<String>): String {
        if (text.isEmpty()) return text
        var out = secrets.asSequence().map { it.trim() }.filter { it.length >= MIN_LEN }.distinct().sortedByDescending { it.length }
            .fold(text) { acc, v -> if (acc.contains(v)) acc.replace(v, MASK) else acc }
        patterns.forEach { re -> out = re.replace(out, MASK) }
        return out
    }

    fun containsSecret(text: String, secrets: Collection<String>) = redact(text, secrets) != text
}

object ConnectionTexts {
    /** Tool-result text for the model after the user saved and the app tested a connection (no secret inside). */
    fun saved(kind: ConnectionKind, detail: String, secrets: Collection<String>) =
        SecretRedactor.redact("✓ ${kind.label} connected and verified. $detail Continue the task.", secrets)
    fun failed(kind: ConnectionKind, error: String, secrets: Collection<String>) =
        SecretRedactor.redact("${kind.label}: the test failed: $error", secrets)
    const val CANCELLED = "The user cancelled the connection. Do not ask for the secret in chat; continue without it or explain what is needed."
    const val SUBAGENT = "Only the main agent can ask the user for a connection. Report back that it is needed."
}

/** Redacts every message that is about to be sent to a model. */
object ContextRedaction {
    fun forModel(messages: List<com.pocketagent.app.llm.LlmMessage>, secrets: Collection<String>) = messages.map { m ->
        m.copy(content = SecretRedactor.redact(m.content, secrets),
            toolCalls = m.toolCalls.map { it.copy(arguments = SecretRedactor.redact(it.arguments, secrets)) })
    }
}

/** Where connections are saved (SecureStore in the app; a fake in unit tests). */
interface ConnectionStore {
    fun providers(): List<com.pocketagent.app.llm.ProviderConfig>
    fun saveProvider(p: com.pocketagent.app.llm.ProviderConfig)
    fun githubAccounts(): List<com.pocketagent.app.git.GitHubAccount>
    fun upsertGithub(a: com.pocketagent.app.git.GitHubAccount)
    fun mcpServers(): List<com.pocketagent.app.mcp.McpServerConfig>
    fun saveMcp(c: com.pocketagent.app.mcp.McpServerConfig)
    fun setSecret(name: String, value: String)
    fun allSecretValues(): List<String>
}

data class ConnectionResult(val ok: Boolean, val text: String)

/**
 * Saves a secret the user typed into the connection sheet, after testing it. Returns a text that is safe to put
 * in the chat and the model context (all known secrets plus the new one are redacted from it).
 */
class ConnectionService(
    private val store: ConnectionStore,
    private val testProvider: suspend (com.pocketagent.app.llm.ProviderConfig) -> Int,          // number of models
    private val githubUser: suspend (String) -> com.pocketagent.app.git.GhUser,
    private val testMcp: suspend (com.pocketagent.app.mcp.McpServerConfig) -> Int,              // number of tools
    private val setProjectAccount: suspend (project: String, login: String) -> Unit = { _, _ -> },
    private val gitIdentity: suspend (project: String, account: com.pocketagent.app.git.GitHubAccount) -> String? = { _, _ -> null },
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun mcpServer(name: String?) = store.mcpServers().firstOrNull { it.id == name || it.name.equals(name, true) }

    suspend fun submit(req: ConnectionRequest, secret0: String, project: String?, via: String = "token"): ConnectionResult {
        val secret = secret0.trim()
        val redactSet = store.allSecretValues() + secret
        if (secret.isEmpty()) return ConnectionResult(false, "empty")
        return try {
            val detail = when (val type = req.kind.provider) {
                null -> when (req.kind) {
                    ConnectionKind.GITHUB -> saveGithub(secret, via, project)
                    ConnectionKind.MCP -> {
                        val s = mcpServer(req.name) ?: return ConnectionResult(false, "No MCP server named '${req.name}'.")
                        val auth = if (secret.contains(' ')) secret else "Bearer $secret"
                        val cfg = s.copy(authValue = auth, cachedTools = emptyList())
                        val n = testMcp(cfg)
                        store.saveMcp(cfg)
                        "MCP server '${s.name}' answered with $n tools."
                    }
                    else -> {
                        val name = req.name ?: return ConnectionResult(false, "name missing")
                        store.setSecret(name, secret)
                        "Saved as secret '$name'. Use {{secret:$name}} in http_request."
                    }
                }
                else -> {
                    val existing = store.providers().firstOrNull { it.type == type }
                    val p = existing?.copy(apiKey = secret) ?: com.pocketagent.app.llm.ProviderConfig(
                        id = java.util.UUID.randomUUID().toString(), type = type, name = type.label, baseUrl = type.defaultBaseUrl,
                        apiKey = secret, model = type.defaultModel)
                    val n = testProvider(p)
                    store.saveProvider(p)
                    "${type.label} key works ($n models available)" + if (existing == null) "; added as provider '${p.name}' (model ${p.model})." else "; provider '${p.name}' updated."
                }
            }
            ConnectionResult(true, ConnectionTexts.saved(req.kind, detail, redactSet))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            ConnectionResult(false, SecretRedactor.redact(e.message ?: e.javaClass.simpleName, redactSet).take(400))
        }
    }

    /** Uses an already connected account for this project (no secret involved). */
    suspend fun useGithubAccount(login: String, project: String?): ConnectionResult {
        val a = store.githubAccounts().firstOrNull { it.login.equals(login, true) } ?: return ConnectionResult(false, "No account @$login")
        return ConnectionResult(true, ConnectionTexts.saved(ConnectionKind.GITHUB, githubDetail(a, project), store.allSecretValues()))
    }

    private suspend fun saveGithub(token: String, via: String, project: String?): String {
        val u = githubUser(token)
        val a = com.pocketagent.app.git.GitHubAccount(u.login, token, u.id, u.name, u.email, via, now())
        store.upsertGithub(a)
        return githubDetail(a, project)
    }

    private suspend fun githubDetail(a: com.pocketagent.app.git.GitHubAccount, project: String?): String {
        val sb = StringBuilder("GitHub account @${a.login}")
        if (project != null) {
            setProjectAccount(project, a.login)
            sb.append(" is now used for this project.")
            gitIdentity(project, a)?.let { sb.append(' ').append(it) }
        } else sb.append(" is connected.")
        return sb.toString()
    }
}
