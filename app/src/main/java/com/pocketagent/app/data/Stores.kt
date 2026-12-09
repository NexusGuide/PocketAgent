package com.pocketagent.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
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
    val maxSteps: Int = 25,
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
    val execWizardSeen: Boolean = false,
    val accent: String = "aurora",           // accent palette id
    val fontScale: Float = 1f,
    val appLock: Boolean = false,
    val onboardingDone: Boolean = false,
    val chatProvider: String = "",
    val chatModel: String = "",
)

/** Plain (non-secret) settings. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Settings> = _state.asStateFlow()

    private fun read() = Settings(
        theme = prefs.getString("theme", "dark")!!,
        language = prefs.getString("language", "system")!!,
        autoApprove = prefs.getBoolean("autoApprove", false),
        maxSteps = prefs.getInt("maxSteps", 25),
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
        execWizardSeen = prefs.getBoolean("execWizardSeen", false),
        accent = prefs.getString("accent", "aurora")!!,
        fontScale = prefs.getFloat("fontScale", 1f),
        appLock = prefs.getBoolean("appLock", false),
        // existing installs (v1.0 had first-run data) skip onboarding
        onboardingDone = prefs.getBoolean("onboardingDone", prefs.contains("theme") || prefs.getBoolean("firstRunDone", false)),
        chatProvider = prefs.getString("chatProvider", "")!!,
        chatModel = prefs.getString("chatModel", "")!!,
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
            .putBoolean("execWizardSeen", n.execWizardSeen)
            .putString("accent", n.accent)
            .putFloat("fontScale", n.fontScale)
            .putBoolean("appLock", n.appLock)
            .putBoolean("onboardingDone", n.onboardingDone)
            .putString("chatProvider", n.chatProvider)
            .putString("chatModel", n.chatModel)
            .apply()
        _state.value = n
    }

    var notifAsked: Boolean
        get() = prefs.getBoolean("notifAsked", false)
        set(v) { prefs.edit().putBoolean("notifAsked", v).apply() }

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

    private val _githubToken = MutableStateFlow(prefs.getString("github_token", null))
    val githubToken: StateFlow<String?> = _githubToken.asStateFlow()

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

    fun setGithubToken(token: String?) {
        prefs.edit().apply { if (token.isNullOrBlank()) remove("github_token") else putString("github_token", token.trim()) }.apply()
        _githubToken.value = token?.trim()?.ifBlank { null }
    }

    var githubLogin: String?
        get() = prefs.getString("github_login", null)
        set(v) { prefs.edit().putString("github_login", v).apply() }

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
