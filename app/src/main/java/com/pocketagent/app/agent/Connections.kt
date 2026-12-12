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
data class ConnectionRequest(val kind: ConnectionKind, val name: String?, val reason: String?,
    /** v1.3.3: why the app shows the card although something may be saved (e.g. "GitHub rejected the saved token…") */
    val status: String? = null,
    /** v1.3.5: the GitHub problem behind [status] ([GithubAuthCheck.Problem] name), the account it is about and how it was added (device | token) */
    val problem: String? = null, val problemLogin: String? = null, val problemVia: String? = null) {
    /** v1.3.5: the saved sign-in of [problemLogin] no longer works (401 / expired): «Use @login» cannot help, only a new sign-in. */
    val signInDead: Boolean get() = problem == GithubAuthCheck.Problem.REJECTED.name || problem == GithubAuthCheck.Problem.EXPIRED.name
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
            return ConnectionRequest(kind, name, s("reason")?.take(300), s("app_status")?.take(400),
                s("app_problem")?.take(40), s("app_login")?.take(100), s("app_via")?.take(20)) to null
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
    /** Short line for a saved card: "Connected to GitHub as @x with repo scope" (the rest of the tool result is for the model). */
    fun savedLine(content: String): String = content.removePrefix("✓ ").substringBefore(" — proceed").substringBefore(" Continue the task.").substringBefore("\n")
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

/** [problem]: v1.3.5, the [GithubAuthCheck.Problem] name when a GitHub check refused (lets the card switch to «sign in again»). */
data class ConnectionResult(val ok: Boolean, val text: String, val problem: String? = null)

/**
 * Saves a secret the user typed into the connection sheet, after testing it. Returns a text that is safe to put
 * in the chat and the model context (all known secrets plus the new one are redacted from it).
 */
class ConnectionService(
    private val store: ConnectionStore,
    private val testProvider: suspend (com.pocketagent.app.llm.ProviderConfig) -> Int,          // number of models
    private val githubUser: suspend (String) -> com.pocketagent.app.git.GhUser,
    /** v1.3.3: token check with scopes (falls back to [githubUser] without scopes) */
    private val githubAuth: (suspend (String) -> com.pocketagent.app.git.GhAuth)? = null,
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
            if (req.kind == ConnectionKind.GITHUB) {
                // v1.3.3: one success text for every GitHub connect ("Connected as @login with repo scope — proceed")
                val a = saveGithubAccount(secret, via)
                val detail = githubDetail(a, project)
                return ConnectionResult(true, SecretRedactor.redact(GithubAuthCheck.connectedText(a) + projectLine(detail, project), redactSet))
            }
            val detail = when (val type = req.kind.provider) {
                null -> when (req.kind) {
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

    private fun projectLine(detail: String, project: String?) = if (project == null) "" else "\n" + detail

    /** Uses an already connected account for this project (no secret involved). */
    suspend fun useGithubAccount(login: String, project: String?): ConnectionResult {
        val a = store.githubAccounts().firstOrNull { it.login.equals(login, true) } ?: return ConnectionResult(false, "No account @$login")
        val detail = githubDetail(a, project)
        return ConnectionResult(true, SecretRedactor.redact(GithubAuthCheck.connectedText(a) + projectLine(detail, project), store.allSecretValues()))
    }

    /**
     * Tests a GitHub token (GET /user + scopes) and saves it as an account — the card, its sheet and Settings → GitHub all
     * use this, so the account always lands in the same store with its scopes, refresh token and expiry. A classic token
     * without the `repo` scope is refused with the reason (it could not push, and the agent would ask again).
     */
    suspend fun saveGithubAccount(token: String, via: String): com.pocketagent.app.git.GitHubAccount {
        val auth = githubAuth?.invoke(token) ?: com.pocketagent.app.git.GhAuth(githubUser(token), null)
        val u = auth.user
        val extra = com.pocketagent.app.git.DeviceFlow.issued.remove(token)
        val scopes = auth.scopes ?: extra?.scope
        if (GithubAuthCheck.scopeInfo(token, scopes) == GithubAuthCheck.Scope.MISSING_REPO)
            throw IllegalArgumentException("This token of @${u.login} lacks the 'repo' scope (it has: ${scopes?.ifBlank { "none" }}), so it cannot push or open pull requests. Create a token with 'repo' or sign in with the browser.")
        val a = com.pocketagent.app.git.GitHubAccount(u.login, token, u.id, u.name, u.email, via, now(), scopes = scopes,
            refreshToken = extra?.refreshToken, expiresAt = extra?.expiresIn?.let { now() + it * 1000 } ?: 0, checkedAt = now())
        store.upsertGithub(a)
        return a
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

/**
 * v1.3.3: before request_connection(kind=github) shows a card, the saved account is checked: a token that GitHub accepts
 * (GET /user) answers "connected as @login" at once, an expired one is refreshed with its refresh token, and the
 * card is shown only when there is no account, the token is rejected and cannot be refreshed, or it cannot write to
 * repositories — with the exact reason. Classic tokens are judged by their scopes (X-OAuth-Scopes); fine-grained and
 * GitHub App tokens have no classic scopes, so they are judged by a repository permission check instead (when the
 * project's repository is known). Pure (I/O injected); unit-tested in GithubConnectTest.
 */
class GithubAuthCheck(
    private val validate: suspend (token: String) -> com.pocketagent.app.git.GhAuth,
    private val refresh: suspend (refreshToken: String) -> com.pocketagent.app.git.DeviceFlow.Poll.Token,
    private val save: (com.pocketagent.app.git.GitHubAccount) -> Unit,
    /** can this token push to owner/repo? true / false (no access) / throws (unknown: offline, server error) */
    private val repoAccess: (suspend (token: String, owner: String, repo: String) -> Boolean)? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    sealed class Result {
        /** Usable account; [text] is the tool result for the model. [verified] false = GitHub could not be reached. */
        data class Connected(val account: com.pocketagent.app.git.GitHubAccount, val text: String, val verified: Boolean = true) : Result()
        /**
         * The card is needed; [reason] says exactly why (shown on the card and sent to the model). v1.3.5: [problem] classifies
         * it and [account] is the account it is about (null when none is connected).
         */
        data class NeedsCard(val reason: String, val problem: Problem = Problem.NO_ACCOUNT, val account: com.pocketagent.app.git.GitHubAccount? = null) : Result()
    }

    enum class Scope { HAS_REPO, MISSING_REPO, UNKNOWN }

    /** v1.3.5: why a card is needed. REJECTED / EXPIRED = the saved sign-in is dead (only a new sign-in helps). */
    enum class Problem { NO_ACCOUNT, REJECTED, EXPIRED, MISSING_SCOPE, NO_PUSH }

    companion object {
        /** Fine-grained PATs and GitHub App user / installation tokens: permissions instead of classic scopes. */
        fun isFineGrained(token: String) = token.startsWith("github_pat_") || token.startsWith("ghu_") || token.startsWith("ghs_")

        /** What the scopes say about pushing. A missing header (or a fine-grained token) is UNKNOWN, never "missing repo". */
        fun scopeInfo(token: String, scopes: String?): Scope = when {
            isFineGrained(token) || scopes == null -> Scope.UNKNOWN
            scopes.isBlank() -> if (token.startsWith("ghp_") || token.startsWith("gho_")) Scope.MISSING_REPO else Scope.UNKNOWN
            scopes.split(',').map { it.trim() }.any { it == "repo" || it == "public_repo" } -> Scope.HAS_REPO
            else -> Scope.MISSING_REPO
        }

        /**
         * v1.3.5: the reason text when the saved sign-in no longer works. Accounts added with the browser sign-in never
         * mention a "token" (the user never saw one); pasted tokens keep the token wording.
         */
        fun deadText(a: com.pocketagent.app.git.GitHubAccount, expired: Boolean): String = if (a.via == "device")
            "The GitHub sign-in of @${a.login} has expired or was revoked on GitHub (GitHub answered 401). Sign in again with the browser on the card; reading public repositories does not need it."
        else if (expired) "The GitHub token of @${a.login} has expired. Sign in again with the browser or paste a new token."
        else "GitHub rejected the saved token of @${a.login} (401: revoked or expired). Sign in again with the browser or paste a new token."

        /** Kept for callers that only have the scopes: null = cannot tell → OK. */
        fun hasRepoScope(scopes: String?): Boolean = scopes == null ||
            scopes.split(',').map { it.trim() }.any { it == "repo" || it == "public_repo" }

        /**
         * The one success text the model gets — after the pre-check and after any successful connect (card, sheet, Settings).
         * It says plainly that nothing else is needed, so the agent proceeds instead of asking again.
         */
        fun connectedText(a: com.pocketagent.app.git.GitHubAccount, verified: Boolean = true): String {
            val access = when {
                !verified -> "(could not reach GitHub to re-check the token right now; it worked before)"
                scopeInfo(a.token, a.scopes) == Scope.HAS_REPO -> "with repo scope"
                a.via == "device" -> "with repository access"
                else -> "with repository access (fine-grained token)"
            }
            return "✓ Connected to GitHub as @${a.login} $access — proceed. No sign-in is needed: git_push, github_create_pr and the github_* tools " +
                "use this account directly. Do NOT call request_connection for GitHub again. Continue the task."
        }
    }

    suspend fun check(acc: com.pocketagent.app.git.GitHubAccount?, needRepo: Boolean = true, repo: Pair<String, String>? = null): Result {
        if (acc == null) return Result.NeedsCard("No GitHub account is connected in Pocket Agent yet.")
        var a = acc
        // expiring user token past its expiry: refresh first (only for apps with expiring tokens; OAuth App tokens never expire)
        if (a.expiresAt > 0 && now() >= a.expiresAt - 60_000) {
            a = tryRefresh(a) ?: return Result.NeedsCard(deadText(a, expired = true), Problem.EXPIRED, a)
        }
        val auth = try { validate(a.token) } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: com.pocketagent.app.git.GhHttpException) {
            if (e.code != 401) return Result.Connected(a, connectedText(a, false), verified = false)
            val r = tryRefresh(a) ?: return Result.NeedsCard(deadText(a, expired = false), Problem.REJECTED, a)
            a = r
            try { validate(a.token) } catch (e2: kotlinx.coroutines.CancellationException) { throw e2 } catch (e2: Exception) {
                return Result.NeedsCard(deadText(a, expired = false), Problem.REJECTED, a)
            }
        } catch (e: Exception) {
            // offline / timeout: the token is not known to be bad, so do not ask the user to sign in again
            return Result.Connected(a, connectedText(a, false), verified = false)
        }
        val prev = a
        a = prev.copy(login = auth.user.login, id = if (auth.user.id > 0) auth.user.id else prev.id, name = auth.user.name ?: prev.name,
            email = auth.user.email ?: prev.email, scopes = auth.scopes ?: prev.scopes.takeUnless { isFineGrained(prev.token) }, checkedAt = now())
        save(a)
        if (needRepo) when (scopeInfo(a.token, auth.scopes)) {
            Scope.MISSING_REPO -> return Result.NeedsCard(
                if (a.via == "device") "The GitHub sign-in of @${a.login} works but was not given repository access (needed to push and open pull requests). Sign in again with the browser and allow repository access."
                else "The token of @${a.login} works but lacks the 'repo' scope needed to push and open pull requests (it has: ${auth.scopes?.ifBlank { "none" }}). Sign in again or use a token with 'repo'.",
                Problem.MISSING_SCOPE, a)
            Scope.UNKNOWN -> if (repo != null && repoAccess != null) {
                val ok = try { repoAccess.invoke(a.token, repo.first, repo.second) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                if (ok == false) return Result.NeedsCard(
                    if (a.via == "device") "@${a.login} is signed in but cannot push to ${repo.first}/${repo.second} (no write permission for this repository on GitHub)."
                    else "The token of @${a.login} works but cannot push to ${repo.first}/${repo.second} (no write permission for this repository — give the fine-grained token 'Contents: Read and write' on it, or sign in with the browser).",
                    Problem.NO_PUSH, a)
            }
            Scope.HAS_REPO -> {}
        }
        return Result.Connected(a, connectedText(a))
    }

    private suspend fun tryRefresh(a: com.pocketagent.app.git.GitHubAccount): com.pocketagent.app.git.GitHubAccount? {
        val rt = a.refreshToken ?: return null
        return try {
            val t = refresh(rt)
            a.copy(token = t.token, refreshToken = t.refreshToken ?: rt, expiresAt = t.expiresIn?.let { now() + it * 1000 } ?: 0, scopes = t.scope ?: a.scopes)
                .also(save)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
    }
}

/**
 * v1.3.3: the GitHub requests waiting for the user (request_connection cards). Every successful connect — the card's
 * browser sign-in or token, «Use @login», or Settings → GitHub — calls [resolvable], which re-checks each waiting request
 * against the account its project now uses and returns the ones to complete with the success text, so the waiting run
 * continues at once. A request made while an account works never reaches this list ([preCheck] short-circuits it).
 */
class GithubRequests(
    private val check: GithubAuthCheck,
    private val accountFor: suspend (project: String?) -> com.pocketagent.app.git.GitHubAccount?,
    private val repoFor: suspend (project: String?) -> Pair<String, String>? = { null },
) {
    private val waiting = java.util.concurrent.ConcurrentHashMap<Long, String>()   // message id → project ("" = none)

    suspend fun preCheck(project: String?): GithubAuthCheck.Result = check.check(accountFor(project), needRepo = true, repo = repoFor(project))

    fun register(id: Long, project: String?) { waiting[id] = project ?: "" }
    fun unregister(id: Long) { waiting.remove(id) }
    fun pending(): Set<Long> = waiting.keys.toSet()

    /** Waiting requests that the current accounts satisfy: id → success tool result. They are unregistered. */
    suspend fun resolvable(): List<Pair<Long, String>> = waiting.entries.toList().mapNotNull { (id, p) ->
        val project = p.ifEmpty { null }
        when (val r = preCheck(project)) {
            is GithubAuthCheck.Result.Connected -> if (waiting.remove(id) != null) id to r.text else null
            is GithubAuthCheck.Result.NeedsCard -> null
        }
    }
}

/** v1.3.3: GitHub push / PR failures that look like a sign-in problem, and what the agent is told then (pure; unit-tested). */
object GithubPushErrors {
    private val authWords = listOf("not authorized", "authentication", "bad credentials", "401", "403", "permission", "denied",
        "requires authentication", "resource not accessible", "invalid username or password", "unauthorized", "forbidden")

    fun isAuth(text: String): Boolean = text.lowercase().let { t -> authWords.any { t.contains(it) } }

    /** JGit reports a refused push as a status line instead of an exception. */
    fun rejected(pushResult: String): Boolean = pushResult.contains("REJECTED") || pushResult.contains("NOT_ATTEMPTED")

    /** The saved token itself is the problem: the agent should ask for a connection (the card shows [reason]). */
    fun needsSignIn(reason: String, raw: String) =
        "$raw\n\nGitHub sign-in problem: $reason Call request_connection with kind=github so the user can fix it, then retry the push."

    /** The token works: signing in again will not help, so the agent must not ask for a connection. */
    fun refused(login: String, repo: Pair<String, String>?, raw: String, verified: Boolean) =
        "$raw\n\n" + (if (verified) "The saved GitHub sign-in of @$login works and has repository access" else "GitHub could not be reached to re-check the sign-in of @$login") +
            ", so this is not a sign-in problem — do NOT call request_connection again (signing in again will not help). " +
            "Likely causes: @$login has no write access to ${repo?.let { "${it.first}/${it.second}" } ?: "this repository"}, the branch is protected, the push is not a fast-forward, " +
            "or the repository's organisation has not approved the Pocket Agent app (an org owner approves it under Settings → Third-party access). Tell the user what happened."
}

/** v1.3.5: what the agent is told after a GitHub read went out without sign-in (pure; unit-tested). */
object GithubReadNotes {
    fun note(anonymous: Boolean, rejected: Boolean, login: String?): String = when {
        !anonymous -> ""
        rejected -> "\n\n(Read without GitHub sign-in: GitHub no longer accepts the saved sign-in of @$login, but this repository is public so nothing is needed to read it. " +
            "Keep working; call request_connection(kind=github) only if you must push, open a pull request or read a private repository.)"
        else -> "\n\n(Read without GitHub sign-in: public data only. A private repository or a push needs request_connection(kind=github).)"
    }
}

/** v1.3.3: connection state lines for the agent's system context (every turn). */
object ConnectionState {
    fun githubLine(gh: com.pocketagent.app.git.GitHubAccount?, allLogins: List<String> = emptyList()): String =
        if (gh == null) "GitHub: NOT connected. If a task needs GitHub (private repos, push, PRs), call request_connection with kind=github first. Public repositories can be read with github_read_repo (owner/name) without any sign-in."
        else "GitHub: CONNECTED as @${gh.login}" + (gh.scopes?.takeIf { it.isNotBlank() }?.let { " (token scopes: $it)" } ?: "") +
            (if (allLogins.size > 1) "; other connected accounts: " + allLogins.filterNot { it.equals(gh.login, true) }.joinToString { "@$it" } else "") +
            ". Do NOT call request_connection for GitHub: git_push, github_create_pr, github_list_repos, github_read_repo and the other github_* tools already use this account. " +
            "When the user mentions a repository by name it is one of @${gh.login}'s repos: find it with github_list_repos and read it with github_read_repo (API, works for private repos). Never send the user to github.com and never use fetch_url/web_fetch for github.com. " +
            "Reads of public repositories keep working without sign-in even if the saved sign-in stops working; only if a push, a pull request or a private repository fails with 401 / bad credentials call request_connection(kind=github) — the app re-checks the sign-in first."
}
