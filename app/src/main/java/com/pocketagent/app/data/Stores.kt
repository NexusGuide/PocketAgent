package com.pocketagent.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.pocketagent.app.git.GitHubAccount
import com.pocketagent.app.git.GitHubAccounts
import com.pocketagent.app.llm.ProviderConfig
import com.pocketagent.app.mcp.McpServerConfig
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

data class Settings(
    val theme: String = "dark",          // dark | light | system
    val language: String = "fa",         // fa | en | system
    val autoApprove: Boolean = false,
    val maxSteps: Int = 50,
    val contextTokens: Int = 60000,      // compaction threshold (estimated tokens)
    val gitAuthorName: String = "",
    val gitAuthorEmail: String = "",
    val autoApproveCommands: Boolean = false,
    val sharedStorage: Boolean = false,      // projects in /sdcard/PocketAgent/projects (Termux-reachable)
    val autocomplete: Boolean = false,
    val autocompleteProvider: String = "",
    val autocompleteModel: String = "",
    val embedProvider: String = "",
    val embedModel: String = "",
    val globalRules: String = "",
    val commandTimeout: Int = 300,
    val engine: String = "auto",             // auto | termux | builtin
    val termuxConnected: Boolean = false,    // last RUN_COMMAND test succeeded
    val termuxSharedIpc: Boolean = false,    // v1.3.1: legacy — stream Termux output through /sdcard/PocketAgent/.run (needs Termux storage permission); v1.3.2: reset to off once
    val termuxBatteryTipDone: Boolean = false, // v1.3.2: "Already done" on the Termux battery / autostart tip (hides it for good)
    val execWizardSeen: Boolean = false,
    val accent: String = "aurora",           // accent palette id
    val fontScale: Float = 1f,
    val appLock: Boolean = false,
    val onboardingDone: Boolean = false,
    val chatProvider: String = "",
    val chatModel: String = "",
    val voiceLanguage: String = "auto",      // v1.2: auto (follow app language) | fa | en
    val voiceCloud: Boolean = false,         // v1.3.1: transcribe with Whisper (OpenAI / Groq key), auto language detection
    val stepDetails: Boolean = false,        // v1.2: agent runs expanded (live step list) instead of the quiet one-line view
    val showMsgTokens: Boolean = false,      // v1.2: token counters under each message
    val bgTipDismissed: Boolean = false,     // v1.2: "keep running in background" tip in chat dismissed
    val autostartDone: Boolean = false,      // v1.2 hotfix: user came back from the MIUI/HyperOS autostart page (cannot be read)
    val autostartOpened: Boolean = false,    // v1.2 hotfix: autostart page was opened; becomes autostartDone on the next resume
    val crashSeenAt: Long = 0,               // v1.2 hotfix: newest crash log the user already saw
    val alwaysRunProjects: Set<String> = emptySet(),
    val autoApproveReadOnly: Boolean = false,
    // v1.2 part 5-6
    val netConnectTimeout: Int = 20,          // seconds
    val netReadTimeout: Int = 120,            // seconds (streaming responses)
    val fallbackProvider: String = "",        // used for the rest of a run when the chat's provider is out of credit
    val fallbackModel: String = "",
    val lowBalanceUsd: Float = 1f,
    val fimAutocomplete: Boolean = true,      // real FIM endpoints (DeepSeek, Codestral) for editor autocomplete
    val editorWrap: Boolean = false,
    // v1.3.3: approval policy (Settings → Permissions); replaces autoApprove / autoApproveCommands / autoApproveReadOnly
    val permMode: String = "auto",           // auto | ask | full
    val permAuto: Set<String> = com.pocketagent.app.util.PermPolicy.encode(com.pocketagent.app.util.PermPolicy.DEFAULT_AUTO), // v1.2 hotfix: commands that only read (checked locally) run without asking // v1.2 hotfix: projects whose commands run without asking ("always for this project")
)

/** Plain (non-secret) settings. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Settings> = _state.asStateFlow()

    init {
        // v1.3.2: persist the one-shot legacy-channel reset right away (so it happens exactly once)
        if (!prefs.getBoolean("termuxSharedIpc_v132", false)) prefs.edit().putBoolean("termuxSharedIpc", false).putBoolean("termuxSharedIpc_v132", true).apply()
        // v1.3.3: one-time move to the Auto approval policy (new and existing installs)
        if (!prefs.contains("permMode")) {
            val (m, auto) = com.pocketagent.app.util.PermPolicy.migrate(prefs.getBoolean("autoApproveCommands", false))
            prefs.edit().putString("permMode", m.key).putStringSet("permAuto", com.pocketagent.app.util.PermPolicy.encode(auto)).apply()
            _state.value = read()
        }
    }

    private fun read() = Settings(
        theme = prefs.getString("theme", "dark")!!,
        language = prefs.getString("language", "system")!!,
        autoApprove = prefs.getBoolean("autoApprove", false),
        // v1.2: default 50 steps; the old default 25 (stored by any settings change) is raised once
        maxSteps = prefs.getInt("maxSteps", 50).let { if (it == 25 && !prefs.getBoolean("maxSteps_v12", false)) 50 else it },
        contextTokens = prefs.getInt("contextTokens", 60000),
        gitAuthorName = prefs.getString("gitAuthorName", "")!!,
        gitAuthorEmail = prefs.getString("gitAuthorEmail", "")!!,
        autoApproveCommands = prefs.getBoolean("autoApproveCommands", false),
        sharedStorage = prefs.getBoolean("sharedStorage", false),
        autocomplete = prefs.getBoolean("autocomplete", false),
        autocompleteProvider = prefs.getString("autocompleteProvider", "")!!,
        autocompleteModel = prefs.getString("autocompleteModel", "")!!,
        embedProvider = prefs.getString("embedProvider", "")!!,
        embedModel = prefs.getString("embedModel", "")!!,
        globalRules = prefs.getString("globalRules", "")!!,
        commandTimeout = prefs.getInt("commandTimeout", 300),
        engine = prefs.getString("engine", "auto")!!,
        termuxConnected = prefs.getBoolean("termuxConnected", false),
        // v1.3.2: one-shot reset to off for existing installs; a later explicit switch-on is kept (flag written below / on update)
        termuxSharedIpc = com.pocketagent.app.termux.TermuxStorage.sharedIpcAfterMigration(prefs.getBoolean("termuxSharedIpc", false), prefs.getBoolean("termuxSharedIpc_v132", false)),
        termuxBatteryTipDone = prefs.getBoolean("termuxBatteryTipDone", false),
        execWizardSeen = prefs.getBoolean("execWizardSeen", false),
        accent = prefs.getString("accent", "aurora")!!,
        fontScale = prefs.getFloat("fontScale", 1f),
        appLock = prefs.getBoolean("appLock", false),
        // existing installs (v1.0 had first-run data) skip onboarding
        onboardingDone = prefs.getBoolean("onboardingDone", prefs.contains("theme") || prefs.getBoolean("firstRunDone", false)),
        chatProvider = prefs.getString("chatProvider", "")!!,
        chatModel = prefs.getString("chatModel", "")!!,
        voiceLanguage = prefs.getString("voiceLanguage", "auto")!!,
        voiceCloud = prefs.getBoolean("voiceCloud", false),
        stepDetails = prefs.getBoolean("stepDetails", false),
        showMsgTokens = prefs.getBoolean("showMsgTokens", false),
        bgTipDismissed = prefs.getBoolean("bgTipDismissed", false),
        autostartDone = prefs.getBoolean("autostartDone", false),
        autostartOpened = prefs.getBoolean("autostartOpened", false),
        crashSeenAt = prefs.getLong("crashSeenAt", 0L),
        autoApproveReadOnly = prefs.getBoolean("autoApproveReadOnly", false),
        alwaysRunProjects = prefs.getStringSet("alwaysRunProjects", emptySet())?.toSet() ?: emptySet(),
        netConnectTimeout = prefs.getInt("netConnectTimeout", 20),
        netReadTimeout = prefs.getInt("netReadTimeout", 120),
        fallbackProvider = prefs.getString("fallbackProvider", "")!!,
        fallbackModel = prefs.getString("fallbackModel", "")!!,
        lowBalanceUsd = prefs.getFloat("lowBalanceUsd", 1f),
        fimAutocomplete = prefs.getBoolean("fimAutocomplete", true),
        editorWrap = prefs.getBoolean("editorWrap", false),
        permMode = prefs.getString("permMode", "auto")!!,
        permAuto = prefs.getStringSet("permAuto", null)?.toSet() ?: com.pocketagent.app.util.PermPolicy.encode(com.pocketagent.app.util.PermPolicy.DEFAULT_AUTO),
    )

    fun update(f: (Settings) -> Settings) {
        val n = f(_state.value)
        prefs.edit()
            .putString("theme", n.theme)
            .putString("language", n.language)
            .putBoolean("autoApprove", n.autoApprove)
            .putInt("maxSteps", n.maxSteps)
            .putInt("contextTokens", n.contextTokens)
            .putString("gitAuthorName", n.gitAuthorName)
            .putString("gitAuthorEmail", n.gitAuthorEmail)
            .putBoolean("autoApproveCommands", n.autoApproveCommands)
            .putBoolean("sharedStorage", n.sharedStorage)
            .putBoolean("autocomplete", n.autocomplete)
            .putString("autocompleteProvider", n.autocompleteProvider)
            .putString("autocompleteModel", n.autocompleteModel)
            .putString("embedProvider", n.embedProvider)
            .putString("embedModel", n.embedModel)
            .putString("globalRules", n.globalRules)
            .putInt("commandTimeout", n.commandTimeout)
            .putString("engine", n.engine)
            .putBoolean("termuxConnected", n.termuxConnected)
            .putBoolean("termuxSharedIpc", n.termuxSharedIpc)
            .putBoolean("termuxSharedIpc_v132", true)
            .putBoolean("termuxBatteryTipDone", n.termuxBatteryTipDone)
            .putBoolean("execWizardSeen", n.execWizardSeen)
            .putString("accent", n.accent)
            .putFloat("fontScale", n.fontScale)
            .putBoolean("appLock", n.appLock)
            .putBoolean("onboardingDone", n.onboardingDone)
            .putString("chatProvider", n.chatProvider)
            .putString("chatModel", n.chatModel)
            .putString("voiceLanguage", n.voiceLanguage)
            .putBoolean("voiceCloud", n.voiceCloud)
            .putBoolean("stepDetails", n.stepDetails)
            .putBoolean("showMsgTokens", n.showMsgTokens)
            .putBoolean("bgTipDismissed", n.bgTipDismissed)
            .putBoolean("autostartDone", n.autostartDone)
            .putBoolean("autostartOpened", n.autostartOpened)
            .putLong("crashSeenAt", n.crashSeenAt)
            .putStringSet("alwaysRunProjects", n.alwaysRunProjects)
            .putBoolean("autoApproveReadOnly", n.autoApproveReadOnly)
            .putBoolean("maxSteps_v12", true)
            .putInt("netConnectTimeout", n.netConnectTimeout)
            .putInt("netReadTimeout", n.netReadTimeout)
            .putString("fallbackProvider", n.fallbackProvider)
            .putString("fallbackModel", n.fallbackModel)
            .putFloat("lowBalanceUsd", n.lowBalanceUsd)
            .putBoolean("fimAutocomplete", n.fimAutocomplete)
            .putBoolean("editorWrap", n.editorWrap)
            .putString("permMode", n.permMode)
            .putStringSet("permAuto", n.permAuto)
            .apply()
        _state.value = n
    }

    /** v1.2: per-provider usage → (inputTokens, outputTokens, costMicros). */
    fun addUsage(providerId: String, input: Long, output: Long, costMicros: Long) {
        val k = "usage_" + providerId
        val cur = prefs.getString(k, "0,0,0")!!.split(',').map { it.toLongOrNull() ?: 0 }
        prefs.edit().putString(k, "${cur[0] + input},${cur[1] + output},${cur[2] + costMicros}").apply()
        usageTick.value = usageTick.value + 1
    }
    fun usage(providerId: String): Triple<Long, Long, Long> = prefs.getString("usage_" + providerId, "0,0,0")!!.split(',').map { it.toLongOrNull() ?: 0 }.let { Triple(it[0], it[1], it[2]) }
    fun resetUsage() { prefs.edit().apply { prefs.all.keys.filter { it.startsWith("usage_") }.forEach { remove(it) } }.apply(); usageTick.value = usageTick.value + 1 }
    val usageTick = MutableStateFlow(0)

    var notifAsked: Boolean
        get() = prefs.getBoolean("notifAsked", false)
        set(v) { prefs.edit().putBoolean("notifAsked", v).apply() }

    /** v1.3: effort of the most recently chosen / used chat; new chats start with it. */
    var lastEffort: com.pocketagent.app.llm.Effort
        get() = com.pocketagent.app.llm.Effort.of(prefs.getString("lastEffort", null))
        set(v) { prefs.edit().putString("lastEffort", v.key).apply() }

    init {
        // v1.3: models whose API rejected the effort parameter (see EffortMemory)
        com.pocketagent.app.llm.EffortMemory.load(prefs.getStringSet("effortUnsupported", emptySet())?.toSet() ?: emptySet())
        com.pocketagent.app.llm.EffortMemory.persist = { set -> prefs.edit().putStringSet("effortUnsupported", set).apply() }
    }

    var firstRunDone: Boolean
        get() = prefs.getBoolean("firstRunDone", false)
        set(v) { prefs.edit().putBoolean("firstRunDone", v).apply() }
}

/** Secrets (provider API keys, GitHub token) encrypted with an Android Keystore master key. */
class SecureStore(context: Context) {
    private val prefs: SharedPreferences = run {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "secure_store", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
    private val listSer = ListSerializer(ProviderConfig.serializer())

    private val _providers = MutableStateFlow(readProviders())
    val providers: StateFlow<List<ProviderConfig>> = _providers.asStateFlow()

    private fun readProviders(): List<ProviderConfig> = try {
        prefs.getString("providers", null)?.let { AppJson.decodeFromString(listSer, it) } ?: emptyList()
    } catch (e: Exception) { emptyList() }

    fun saveProvider(p: ProviderConfig) {
        val list = _providers.value.toMutableList()
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) list[i] = p else list.add(p)
        persist(list)
    }

    fun deleteProvider(id: String) = persist(_providers.value.filterNot { it.id == id })

    fun provider(id: String?): ProviderConfig? = _providers.value.firstOrNull { it.id == id }

    private fun persist(list: List<ProviderConfig>) {
        prefs.edit().putString("providers", AppJson.encodeToString(listSer, list)).apply()
        _providers.value = list
    }

    // ---- GitHub accounts (v1.2: several at once; one default; projects may pick their own)
    private val accSer = ListSerializer(GitHubAccount.serializer())
    private val _ghAccounts = MutableStateFlow(readAccounts())
    val githubAccounts: StateFlow<List<GitHubAccount>> = _ghAccounts.asStateFlow()
    private val _ghDefault = MutableStateFlow(prefs.getString("github_default", null) ?: _ghAccounts.value.firstOrNull()?.login)
    val githubDefault: StateFlow<String?> = _ghDefault.asStateFlow()
    private val _githubToken = MutableStateFlow(defaultAccount()?.token)
    /** Token of the default account (null when GitHub is not connected). */
    val githubToken: StateFlow<String?> = _githubToken.asStateFlow()

    private fun readAccounts(): List<GitHubAccount> {
        prefs.getString("github_accounts", null)?.let { j -> return runCatching { AppJson.decodeFromString(accSer, j) }.getOrDefault(emptyList()) }
        // v1.1 → v1.2: one token + login become the first account
        val legacy = prefs.getString("github_token", null)?.trim()?.ifBlank { null } ?: return emptyList()
        val acc = GitHubAccount(login = prefs.getString("github_login", null) ?: "github", token = legacy, addedAt = System.currentTimeMillis())
        prefs.edit().putString("github_accounts", AppJson.encodeToString(accSer, listOf(acc))).putString("github_default", acc.login)
            .remove("github_token").remove("github_login").apply()
        return listOf(acc)
    }

    private fun persistAccounts(list: List<GitHubAccount>, def: String?) {
        prefs.edit().putString("github_accounts", AppJson.encodeToString(accSer, list)).apply { if (def == null) remove("github_default") else putString("github_default", def) }.apply()
        _ghAccounts.value = list; _ghDefault.value = def; _githubToken.value = defaultAccount()?.token
    }

    fun defaultAccount(): GitHubAccount? = GitHubAccounts.resolve(_ghAccounts.value, _ghDefault.value, null)
    fun githubAccount(login: String?): GitHubAccount? = _ghAccounts.value.firstOrNull { login != null && it.login.equals(login, true) }
    @Synchronized fun upsertGithubAccount(a: GitHubAccount, makeDefault: Boolean = false) =
        GitHubAccounts.upsert(_ghAccounts.value, _ghDefault.value, a, makeDefault).let { (l, d) -> persistAccounts(l, d) }
    @Synchronized fun removeGithubAccount(login: String) = GitHubAccounts.remove(_ghAccounts.value, _ghDefault.value, login).let { (l, d) -> persistAccounts(l, d) }
    @Synchronized fun setDefaultGithub(login: String) { if (githubAccount(login) != null) persistAccounts(_ghAccounts.value, githubAccount(login)!!.login) }

    /** Login of the default account (kept for v1.1 callers). */
    val githubLogin: String? get() = defaultAccount()?.login

    /** Every saved secret value (provider keys, GitHub tokens, named secrets, MCP auth) — used to redact them from chat and model context. */
    fun allSecretValues(): List<String> = buildList {
        _providers.value.forEach { add(it.apiKey) }
        _ghAccounts.value.forEach { add(it.token) }
        addAll(_secrets.value.values)
        _mcp.value.forEach { add(it.authValue.removePrefix("Bearer ").trim()) }
    }.filter { it.isNotBlank() }

    // ---- named secrets for http_request ({{secret:NAME}})
    private val mapSer = MapSerializer(String.serializer(), String.serializer())
    private val _secrets = MutableStateFlow(readSecrets())
    val secrets: StateFlow<Map<String, String>> = _secrets.asStateFlow()
    private fun readSecrets(): Map<String, String> = try {
        prefs.getString("named_secrets", null)?.let { AppJson.decodeFromString(mapSer, it) } ?: emptyMap()
    } catch (e: Exception) { emptyMap() }
    fun setSecret(name: String, value: String?) {
        val m = _secrets.value.toMutableMap()
        if (value == null) m.remove(name) else m[name] = value
        prefs.edit().putString("named_secrets", AppJson.encodeToString(mapSer, m)).apply()
        _secrets.value = m
    }

    // ---- MCP servers (whole config incl. auth stored encrypted)
    private val mcpSer = ListSerializer(McpServerConfig.serializer())
    private val _mcp = MutableStateFlow(readMcp())
    val mcpServers: StateFlow<List<McpServerConfig>> = _mcp.asStateFlow()
    private fun readMcp(): List<McpServerConfig> = try {
        prefs.getString("mcp_servers", null)?.let { AppJson.decodeFromString(mcpSer, it) } ?: emptyList()
    } catch (e: Exception) { emptyList() }
    fun saveMcp(c: McpServerConfig) {
        val l = _mcp.value.toMutableList(); val i = l.indexOfFirst { it.id == c.id }
        if (i >= 0) l[i] = c else l.add(c)
        persistMcp(l)
    }
    fun deleteMcp(id: String) = persistMcp(_mcp.value.filterNot { it.id == id })
    private fun persistMcp(l: List<McpServerConfig>) { prefs.edit().putString("mcp_servers", AppJson.encodeToString(mcpSer, l)).apply(); _mcp.value = l }
}
