package com.pocketagent.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.BuildConfig
import com.pocketagent.app.MainActivity
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.exec.TermuxCheck
import com.pocketagent.app.llm.ProviderType
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.theme.Accents
import com.pocketagent.app.ui.theme.LocalGlass

private data class HubRow(val key: String, val title: String, val value: String?, val icon: Int, val tint: Color, val onClick: () -> Unit)
private data class HubSection(val title: String, val rows: List<HubRow>)

@Composable
fun SettingsHubScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val s by app.settings.state.collectAsStateWithLifecycle()
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    val gh by app.secure.githubToken.collectAsStateWithLifecycle()
    val schedules by app.agent.schedules.tasks.collectAsStateWithLifecycle()
    val mcp by app.secure.mcpServers.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var langDialog by remember { mutableStateOf(false) }
    var voiceDialog by remember { mutableStateOf(false) }
    var nameDialog by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    val engine = remember(s.engine, s.termuxConnected) { app.exec.activeEngine() }
    val name = displayName()
    val langLabel = when (s.language) { "fa" -> "فارسی"; "en" -> "English"; else -> stringResource(R.string.lang_system) }
    val voiceLabel = when (s.voiceLanguage) { "fa" -> "فارسی"; "en" -> "English"; else -> stringResource(R.string.voice_lang_auto) }
    val themeLabel = stringResource(when (s.theme) { "light" -> R.string.theme_light; "system" -> R.string.theme_system; else -> R.string.theme_dark })
    val green = Color(0xFF3DDC97); val amber = Color(0xFFFFC15E); val blue = Color(0xFF41B8FF); val pink = Color(0xFFFF8FB1); val violet = Color(0xFF8B9DFF)

    val sections = listOf(
        HubSection(stringResource(R.string.sec_profile), listOf(
            HubRow("accounts", stringResource(R.string.accounts_connections), if (gh != null) (app.secure.githubLogin ?: "GitHub") else null, R.drawable.ic_line_user, g.accent.primary) { nav.navigate("accounts") },
            HubRow("security", stringResource(R.string.security), stringResource(if (s.appLock) R.string.on else R.string.off), R.drawable.ic_line_shield, green) { nav.navigate("security") },
            HubRow("secrets", stringResource(R.string.secrets), null, R.drawable.ic_line_lock, violet) { nav.navigate("secrets") },
        )),
        HubSection(stringResource(R.string.sec_ai), listOf(
            HubRow("providers", stringResource(R.string.providers_models), providers.size.toString(), R.drawable.ic_line_sparkles, g.accent.primary) { nav.navigate("providers") },
            HubRow("usage", stringResource(R.string.usage), null, R.drawable.ic_line_sliders, g.accent.tertiary) { nav.navigate("usage") },
            HubRow("permissions", stringResource(R.string.permissions), stringResource(when (com.pocketagent.app.util.PermMode.of(s.permMode)) {
                com.pocketagent.app.util.PermMode.AUTO -> R.string.perm_mode_auto; com.pocketagent.app.util.PermMode.ASK_ALL -> R.string.perm_mode_ask
                com.pocketagent.app.util.PermMode.FULL_AUTO -> R.string.perm_mode_full }), R.drawable.ic_line_shield, green) { nav.navigate("permissions") },
            HubRow("agent", stringResource(R.string.agent_editor), null, R.drawable.ic_line_sliders, g.accent.secondary) { nav.navigate("settings/advanced") },
            HubRow("skills", stringResource(R.string.skills), null, R.drawable.ic_line_zap, g.accent.tertiary) { nav.navigate("skills") },
            HubRow("memory", stringResource(R.string.memory), null, R.drawable.ic_line_bookmark, pink) { nav.navigate("memory") },
            HubRow("rules", stringResource(R.string.rules), null, R.drawable.ic_line_plan, amber) { nav.navigate("rules") },
        )),
        HubSection(stringResource(R.string.sec_app), listOf(
            HubRow("language", stringResource(R.string.language), langLabel, R.drawable.ic_line_globe, blue) { langDialog = true },
            HubRow("voice", stringResource(R.string.voice_language), voiceLabel, R.drawable.ic_line_mic, pink) { voiceDialog = true },
            HubRow("appearance", stringResource(R.string.appearance), themeLabel, R.drawable.ic_line_sun, g.accent.secondary) { nav.navigate("appearance") },
            HubRow("font", stringResource(R.string.font_size), "${(s.fontScale * 100).toInt()}%", R.drawable.ic_line_type, g.accent.primary) { nav.navigate("appearance") },
        )),
        HubSection(stringResource(R.string.sec_connections), listOf(
            HubRow("github", "GitHub", if (gh != null) stringResource(R.string.connected) else null, R.drawable.ic_line_code, cs.onSurface) { nav.navigate("github") },
            HubRow("mcp", stringResource(R.string.mcp_servers), mcp.size.toString(), R.drawable.ic_line_plug, g.accent.secondary) { nav.navigate("mcp") },
            HubRow("execution", stringResource(R.string.execution), when (engine) { com.pocketagent.app.exec.EngineKind.TERMUX -> "Termux"; com.pocketagent.app.exec.EngineKind.BUILTIN -> stringResource(R.string.engine_builtin); null -> stringResource(R.string.not_set_up) },
                R.drawable.ic_line_terminal, green) { nav.navigate("execution") },
            HubRow("background", stringResource(R.string.background_work), null, R.drawable.ic_line_zap, amber) { nav.navigate("background") },
            HubRow("schedules", stringResource(R.string.scheduled_tasks), schedules.count { it.enabled }.takeIf { it > 0 }?.toString(), R.drawable.ic_line_clock, blue) { nav.navigate("schedules") },
        )),
        HubSection(stringResource(R.string.sec_about), listOf(
            HubRow("about", stringResource(R.string.about), "v" + BuildConfig.VERSION_NAME, R.drawable.ic_line_info, cs.onSurfaceVariant) { about = true },
            HubRow("crash", stringResource(R.string.crash_logs), (app.crashDir.listFiles()?.size ?: 0).toString(), R.drawable.ic_line_alert, cs.error) { nav.navigate("crashes") },
        )),
    )

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 96.dp)) {
            GlassHeader(stringResource(R.string.settings), onBack = { nav.popBackStack() })
            // profile card: avatar, name (tap to edit), app/version line
            if (query.isBlank()) GlassCard(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth(), radius = 20.dp, onClick = { nameDialog = true },
                padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(userInitials(), size = 46.dp) { nameDialog = true }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name ?: stringResource(R.string.set_your_name), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(stringResource(R.string.app_name) + " " + BuildConfig.VERSION_NAME + " · " + stringResource(R.string.on_device_keys), style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Chevron()
                }
            }
            sections.forEach { sec ->
                val rows = sec.rows.filter { query.isBlank() || it.title.contains(query, true) || (it.value?.contains(query, true) == true) || sec.title.contains(query, true) }
                if (rows.isNotEmpty()) GlassGroup(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp), title = sec.title) {
                    rows.forEachIndexed { i, r ->
                        if (i > 0) GroupDivider()
                        SettingRow(r.title, painter = painterResource(r.icon), tint = r.tint, onClick = r.onClick, value = r.value)
                    }
                }
            }
        }
        SearchPill(query, { query = it }, stringResource(R.string.search_settings),
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp).fillMaxWidth())
    }

    if (nameDialog) TextInputDialog(stringResource(R.string.your_name), stringResource(R.string.name), s.gitAuthorName, stringResource(R.string.save),
        onConfirm = { v -> nameDialog = false; app.settings.update { it.copy(gitAuthorName = v) } }, onDismiss = { nameDialog = false })

    if (langDialog) AlertDialog(onDismissRequest = { langDialog = false }, title = { Text(stringResource(R.string.language)) }, text = {
        Column {
            listOf("system" to stringResource(R.string.lang_system), "fa" to "فارسی", "en" to "English").forEach { (k, l) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { app.settings.update { it.copy(language = k) }; MainActivity.applyLanguage(k); langDialog = false }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(s.language == k, null); Spacer(Modifier.width(8.dp)); Text(l)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { langDialog = false }) { Text(stringResource(R.string.close)) } })

    if (voiceDialog) AlertDialog(onDismissRequest = { voiceDialog = false }, title = { Text(stringResource(R.string.voice_language)) }, text = {
        Column {
            listOf("auto" to stringResource(R.string.voice_lang_auto), "fa" to "فارسی (fa-IR)", "en" to "English (en-US)").forEach { (k, l) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { app.settings.update { it.copy(voiceLanguage = k) }; voiceDialog = false }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(s.voiceLanguage == k, null); Spacer(Modifier.width(8.dp)); Text(l)
                }
            }
            Text(stringResource(R.string.voice_toggle_hint), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(8.dp))
            // v1.3.1: optional cloud transcription (Whisper) when an OpenAI or Groq key exists
            val cloudOk = providers.any { com.pocketagent.app.util.VoiceLang.cloudModel(it.type.name) != null && it.apiKey.isNotBlank() }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.voice_cloud))
                    Text(stringResource(if (cloudOk) R.string.voice_cloud_desc else R.string.voice_cloud_needs_key), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Switch(s.voiceCloud && cloudOk, { v -> app.settings.update { it.copy(voiceCloud = v) } }, enabled = cloudOk)
            }
        }
    }, confirmButton = { TextButton(onClick = { voiceDialog = false }) { Text(stringResource(R.string.close)) } })

    if (about) AlertDialog(onDismissRequest = { about = false }, title = { Text(stringResource(R.string.app_name) + " " + BuildConfig.VERSION_NAME) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.about_text))
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.licenses_text), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }, confirmButton = { TextButton(onClick = { about = false }) { Text(stringResource(R.string.close)) } })
}

// ============================================================ Appearance

@Composable
fun AppearanceScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val s by app.settings.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        GlassHeader(stringResource(R.string.appearance), onBack = { nav.popBackStack() })
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionLabel(stringResource(R.string.theme))
            val themes = listOf("dark", "light", "system")
            SegmentedPill(listOf(stringResource(R.string.theme_dark), stringResource(R.string.theme_light), stringResource(R.string.theme_system)),
                themes.indexOf(s.theme).coerceAtLeast(0), { i -> app.settings.update { it.copy(theme = themes[i]) } }, Modifier.fillMaxWidth())
            SectionLabel(stringResource(R.string.accent))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Accents.all.forEach { a ->
                        val sel = s.accent == a.id
                        Box(Modifier.size(if (sel) 48.dp else 42.dp).clip(CircleShape).background(Brush.linearGradient(listOf(a.primary, a.secondary)))
                            .border(if (sel) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            .clickable { app.settings.update { it.copy(accent = a.id) } }, contentAlignment = Alignment.Center) {
                            if (sel) Icon(Icons.Default.Check, null, tint = Color.White)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.accent_name_prefix) + " " + accentName(s.accent), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionLabel(stringResource(R.string.font_size) + " · " + (s.fontScale * 100).toInt() + "%")
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Slider(s.fontScale, { v -> app.settings.update { it.copy(fontScale = (v * 20).toInt() / 20f) } }, valueRange = 0.85f..1.3f, steps = 8)
                Text(stringResource(R.string.font_preview), style = MaterialTheme.typography.bodyLarge)
            }
            // live preview card
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.preview), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(stringResource(R.string.connect), {}, style = PillStyle.PRIMARY, small = true)
                    PillButton(stringResource(R.string.manage), {}, small = true)
                }
            }
        }
    }
}

@Composable
private fun accentName(id: String) = when (id) {
    "ember" -> stringResource(R.string.accent_ember); "lagoon" -> stringResource(R.string.accent_lagoon); "orchid" -> stringResource(R.string.accent_orchid)
    "jade" -> stringResource(R.string.accent_jade); else -> stringResource(R.string.accent_aurora)
}

// ============================================================ Security

@Composable
fun SecurityScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val s by app.settings.state.collectAsStateWithLifecycle()
    val can = remember { BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        GlassHeader(stringResource(R.string.security), onBack = { nav.popBackStack() })
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            GlassCard(Modifier.fillMaxWidth()) {
                SwitchRow(stringResource(R.string.app_lock), stringResource(R.string.app_lock_desc), s.appLock && can == BiometricManager.BIOMETRIC_SUCCESS, icon = Icons.Default.Lock) { v ->
                    if (can == BiometricManager.BIOMETRIC_SUCCESS) app.settings.update { it.copy(appLock = v) }
                }
            }
            if (can != BiometricManager.BIOMETRIC_SUCCESS) Text(stringResource(R.string.app_lock_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.security_keys_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ============================================================ Accounts & Connections

private data class Conn(val key: String, val title: String, val subtitle: String, val connected: Boolean, val section: Int,
                        val brand: Int? = null, val icon: androidx.compose.ui.graphics.vector.ImageVector? = null, val action: () -> Unit)

@Composable
fun AccountsScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    val gh by app.secure.githubToken.collectAsStateWithLifecycle()
    val mcp by app.secure.mcpServers.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val termux = remember(tick) { app.exec.termuxStatus() }
    val storage = remember(tick) { app.projects.sharedAccessGranted() }
    val notif = remember(tick) { Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED }

    val items = buildList {
        ProviderType.entries.forEach { t ->
            val p = providers.firstOrNull { it.type == t }
            add(Conn("p_" + t.name, if (t == ProviderType.CUSTOM) stringResource(R.string.custom_provider) else t.label,
                if (p != null) "${p.name} · ${p.model}" else providerBlurb(t), p != null, 0, brandIcon(t), if (brandIcon(t) == null) Icons.Default.Build else null) {
                nav.navigate(Routes.provider(p?.id ?: ("new:" + t.name)))
            })
        }
        add(Conn("github", "GitHub", if (gh != null) (app.secure.githubLogin ?: stringResource(R.string.connected)) else stringResource(R.string.github_sub), gh != null, 1, R.drawable.ic_brand_github) { nav.navigate("github") })
        add(Conn("mcp", stringResource(R.string.mcp_servers), stringResource(R.string.n_servers, mcp.size), mcp.any { it.enabled }, 1, icon = Icons.Default.Share) { nav.navigate("mcp") })
        add(Conn("termux", "Termux", when { termux.kind == TermuxCheck.Kind.MISSING -> stringResource(R.string.termux_sub); termux.ready -> stringResource(R.string.connected) + " · " + (termux.versionName ?: ""); else -> stringResource(R.string.needs_setup) },
            termux.ready, 2, R.drawable.ic_brand_termux) { nav.navigate("execution") })
        add(Conn("storage", stringResource(R.string.storage_access), stringResource(R.string.storage_access_sub), storage, 2, icon = Icons.Default.Home) {
            if (Build.VERSION.SDK_INT >= 30) try { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))) }
                catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            else nav.navigate("execution")
        })
        add(Conn("notif", stringResource(R.string.notifications), stringResource(R.string.notifications_sub), notif, 2, icon = Icons.Default.Notifications) {
            if (Build.VERSION.SDK_INT >= 33 && !notif) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        })
    }
    val filtered = items.filter { (if (tab == 0) it.connected else !it.connected) && (query.isBlank() || it.title.contains(query, true) || it.subtitle.contains(query, true)) }
    val sections = listOf(stringResource(R.string.sec_ai_providers), stringResource(R.string.sec_developer), stringResource(R.string.sec_on_device))

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 110.dp)) {
            GlassHeader(stringResource(R.string.accounts_connections), onBack = { nav.popBackStack() })
            SegmentedPill(listOf(stringResource(R.string.connected), stringResource(R.string.available)), tab, { tab = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth())
            if (filtered.isEmpty()) EmptyState(if (tab == 0) "🔌" else "✨", stringResource(if (tab == 0) R.string.none_connected else R.string.all_connected), stringResource(if (tab == 0) R.string.none_connected_body else R.string.all_connected_body))
            sections.forEachIndexed { si, title ->
                val rows = filtered.filter { it.section == si }
                if (rows.isNotEmpty()) {
                    SectionLabel(title, Modifier.padding(horizontal = 16.dp).padding(top = 10.dp))
                    GlassCard(Modifier.padding(horizontal = 16.dp).fillMaxWidth()) {
                        rows.forEachIndexed { i, c ->
                            if (i > 0) GroupDivider()
                            SettingRow(c.title, c.subtitle, painter = c.brand?.let { painterResource(it) }, icon = c.icon, brand = c.brand != null, onClick = c.action) {
                                PillButton(stringResource(if (c.connected) R.string.manage else R.string.connect), c.action, small = true, style = if (c.connected) PillStyle.TONAL else PillStyle.PRIMARY)
                            }
                        }
                    }
                }
            }
        }
        SearchPill(query, { query = it }, stringResource(R.string.search_accounts),
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 14.dp).fillMaxWidth())
    }
}

@Composable
private fun providerBlurb(t: ProviderType) = when (t) {
    ProviderType.OPENAI -> "GPT-4o, o-series"
    ProviderType.ANTHROPIC -> "Claude"
    ProviderType.GEMINI -> "Gemini 2.5"
    ProviderType.OPENROUTER -> stringResource(R.string.openrouter_blurb)
    ProviderType.DEEPSEEK -> "DeepSeek-V3 / R1"
    ProviderType.GROQ -> stringResource(R.string.groq_blurb)
    ProviderType.CUSTOM -> stringResource(R.string.custom_blurb)
}

/** Full-screen cover shown while the app lock is engaged. */
@Composable
fun LockScreen(onUnlock: () -> Unit) {
    AppBackground {
        Column(Modifier.fillMaxSize().clickable(enabled = true, onClick = {}), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(104.dp).clip(RoundedCornerShape(32.dp)), contentAlignment = Alignment.Center) {
                androidx.compose.foundation.Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
                androidx.compose.foundation.Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.app_locked), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(20.dp))
            PillButton(stringResource(R.string.unlock), onUnlock, style = PillStyle.PRIMARY, icon = Icons.Default.Lock)
        }
    }
}
