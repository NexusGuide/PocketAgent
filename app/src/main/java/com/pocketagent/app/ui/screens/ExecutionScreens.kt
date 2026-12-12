package com.pocketagent.app.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.ProjectConfig
import com.pocketagent.app.data.TerminalEntry
import com.pocketagent.app.exec.*
import com.pocketagent.app.termux.CmdResult
import com.pocketagent.app.termux.TermuxRunner
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.theme.CodeColors
import com.pocketagent.app.ui.theme.LocalGlass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

const val TERMUX_SETUP_CMD = "mkdir -p ~/.termux && echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings && termux-setup-storage"

private val ansiDark = listOf(0xFF1E1E2E, 0xFFFF6B81, 0xFF8FF0B4, 0xFFF9E2AF, 0xFF89B4FA, 0xFFC6A6FF, 0xFF7FE3E0, 0xFFCDD6F4,
    0xFF6C7086, 0xFFFF8FA3, 0xFFA6F3C3, 0xFFFFE8B0, 0xFFA9C8FF, 0xFFD9C2FF, 0xFFA2F0EE, 0xFFFFFFFF).map { Color(it) }
private val ansiLight = listOf(0xFF1E1E2E, 0xFFC62828, 0xFF2E7D32, 0xFF9A6700, 0xFF1565C0, 0xFF7B1FA2, 0xFF00838F, 0xFF424242,
    0xFF757575, 0xFFE53935, 0xFF43A047, 0xFFB28704, 0xFF1E88E5, 0xFF8E24AA, 0xFF00ACC1, 0xFF212121).map { Color(it) }

fun ansiAnnotated(s: String, dark: Boolean): AnnotatedString = buildAnnotatedString {
    val pal = if (dark) ansiDark else ansiLight
    for (sp in Ansi.parse(s)) {
        val fg = sp.fgRgb?.let { Color(0xFF000000 or it.toLong()) } ?: sp.fg?.let { pal[it.coerceIn(0, 15)] } ?: Color.Unspecified
        val bg = sp.bgRgb?.let { Color(0xFF000000 or it.toLong()).copy(alpha = 0.55f) } ?: sp.bg?.let { pal[it.coerceIn(0, 15)].copy(alpha = 0.35f) } ?: Color.Unspecified
        val st = SpanStyle(color = if (sp.dim && fg != Color.Unspecified) fg.copy(alpha = 0.6f) else fg, background = bg,
            fontWeight = if (sp.bold) FontWeight.Bold else null,
            fontStyle = if (sp.italic) androidx.compose.ui.text.font.FontStyle.Italic else null,
            textDecoration = if (sp.underline) androidx.compose.ui.text.style.TextDecoration.Underline else null)
        withStyle(st) { append(sp.text) }
    }
}

/** Live (ANSI) output of one run, re-read whenever the engine reports new output. */
@Composable
fun LiveOutput(runId: String, modifier: Modifier = Modifier, maxHeight: Int = 320) {
    val app = PocketAgentApp.instance
    val tick by app.exec.tick.collectAsStateWithLifecycle()
    val dark = LocalGlass.current.dark
    // whole lines only (a tail never starts mid-line) and wrapped, so log lines are never cut at the edge
    val text = remember(runId, tick) { LogText.tailLines(app.exec.output(runId), 40_000) }
    val sc = rememberScrollState()
    // v1.3.4 (EXEC-24): follow new output only while the view is at (or near) the bottom; scrolling up to read stays put
    var follow by remember(runId) { mutableStateOf(true) }
    LaunchedEffect(sc.isScrollInProgress) { if (!sc.isScrollInProgress) follow = sc.maxValue - sc.value < 48 }
    LaunchedEffect(text.length) { if (follow) sc.scrollTo(sc.maxValue) }
    Ltr {
        Box(modifier.fillMaxWidth().heightIn(max = maxHeight.dp).clip(RoundedCornerShape(14.dp)).background(CodeColors.codeBg).verticalScroll(sc)) {
            SelectionContainer {
                Text(ansiAnnotated(text.ifEmpty { "…" }, dark), fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp, softWrap = true,
                    modifier = Modifier.fillMaxWidth().padding(12.dp))
            }
        }
    }
}

// ============================================================ Execution settings / Termux wizard

@Composable
fun ExecutionScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val s by app.settings.state.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }
    val st = remember(tick, s.termuxConnected) { app.exec.termuxStatus() }
    val storage = remember(tick) { app.projects.sharedAccessGranted() }
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<String?>(null) }
    var linuxRun by remember { mutableStateOf<String?>(null) }
    val builtinProgress by app.exec.builtin.progress.collectAsStateWithLifecycle()
    val inst by app.exec.installer.state.collectAsStateWithLifecycle()
    val termuxIssue by app.exec.termuxIssue.collectAsStateWithLifecycle()
    var builtinTick by remember { mutableIntStateOf(0) }
    val reqPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val reqLegacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val engines = listOf("auto", "termux", "builtin")
    val active = remember(tick, s.engine, s.termuxConnected, builtinTick) { app.exec.activeEngine() }

    fun startTest() {
        if (testing) return
        testing = true; testMsg = null
        scope.launch {
            val ok = app.exec.waitForTermux(attempts = 40, everyMs = 3000) { n, r -> testMsg = context.getString(R.string.test_attempt, n) + (r.error?.let { "\n$it" } ?: "") }
            testing = false; tick++
            testMsg = if (ok) context.getString(R.string.termux_connected_ok) else testMsg
            if (ok && s.engine == "auto") app.settings.update { it.copy(execWizardSeen = true) }
        }
    }
    // auto-test once when the user comes back from Termux with the permission granted
    LaunchedEffect(tick) { if (st.permission && !st.connected && st.kind != TermuxCheck.Kind.MISSING && !testing) { delay(600); startTest() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        GlassHeader(stringResource(R.string.execution), onBack = { nav.popBackStack() })
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---------------------------------------------------------------- engine selector
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.engine), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                SegmentedPill(listOf(stringResource(R.string.engine_auto), "Termux", stringResource(R.string.engine_builtin)), engines.indexOf(s.engine).coerceAtLeast(0),
                    { i -> app.settings.update { it.copy(engine = engines[i]) } }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                StatusDot(active != null, when (active) {
                    EngineKind.TERMUX -> stringResource(R.string.engine_active_termux)
                    EngineKind.BUILTIN -> stringResource(R.string.engine_active_builtin)
                    null -> stringResource(R.string.engine_none)
                })
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.engine_auto_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // ---------------------------------------------------------------- Termux wizard
            SectionLabel("Termux · " + stringResource(R.string.native_speed))
            WizardStep(1, stringResource(R.string.termux_step_install), st.kind == TermuxCheck.Kind.OK) {
                val msg = when (st.kind) {
                    TermuxCheck.Kind.MISSING -> stringResource(R.string.termux_missing)
                    TermuxCheck.Kind.OK -> stringResource(R.string.termux_installed_ok, st.versionName ?: "?", st.source)
                    TermuxCheck.Kind.OUTDATED -> stringResource(R.string.termux_outdated, st.versionName ?: "?")
                    TermuxCheck.Kind.PLAY_STORE -> stringResource(R.string.termux_play_warn)
                }
                Text(msg, style = MaterialTheme.typography.bodySmall, color = if (st.kind == TermuxCheck.Kind.OK) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                if (st.kind != TermuxCheck.Kind.OK) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("F-Droid ↗", { openUrl(context, TermuxCheck.FDROID_URL) }, style = PillStyle.PRIMARY, small = true)
                    PillButton("GitHub ↗", { openUrl(context, TermuxCheck.GITHUB_URL) }, small = true)
                }
            }
            WizardStep(2, stringResource(R.string.termux_step_perm), st.permission) {
                Text(stringResource(R.string.termux_perm_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!st.permission) PillButton(stringResource(R.string.grant), { reqPerm.launch(TermuxRunner.PERMISSION) }, enabled = st.kind != TermuxCheck.Kind.MISSING, style = PillStyle.PRIMARY, small = true)
            }
            WizardStep(3, stringResource(R.string.termux_step_props), st.connected) {
                Text(stringResource(R.string.termux_props_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CodeBlock(TERMUX_SETUP_CMD)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(stringResource(R.string.copy), { clipboard.setText(AnnotatedString(TERMUX_SETUP_CMD)); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() }, icon = Icons.Default.Share, small = true)
                    PillButton(stringResource(R.string.open_termux), { context.packageManager.getLaunchIntentForPackage(TermuxRunner.PKG)?.let { context.startActivity(it) } },
                        enabled = st.kind != TermuxCheck.Kind.MISSING, style = PillStyle.PRIMARY, small = true)
                }
            }
            WizardStep(4, stringResource(R.string.test_connection), st.connected) {
                Text(stringResource(R.string.test_connection_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(if (testing) stringResource(R.string.waiting_for_termux) else stringResource(R.string.test_connection), { startTest() },
                        enabled = st.permission && !testing, style = PillStyle.PRIMARY, small = true)
                    if (testing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                testMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                termuxIssue?.let { TermuxFixCard(it) }
            }
            if (st.kind != TermuxCheck.Kind.MISSING) TermuxDoctorCard({ startTest() }, testing)
            WizardStep(5, stringResource(R.string.project_folder), storage && s.sharedStorage) {
                Text(stringResource(R.string.project_folder_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!storage) PillButton(stringResource(R.string.allow_all_files), {
                    if (Build.VERSION.SDK_INT >= 30) try { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))) }
                        catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    else reqLegacy.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }, style = PillStyle.PRIMARY, small = true)
                else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.shared_storage), Modifier.weight(1f))
                        Switch(s.sharedStorage, { v -> app.settings.update { it.copy(sharedStorage = v) }; app.projects.refresh(); tick++ })
                    }
                    Ltr { Text(app.projects.sharedRoot.path + "\n→ ~/storage/shared/PocketAgent/projects", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    // v1.3.2: projects on shared storage are written by Termux → Termux needs its storage permission (termux-setup-storage);
                    // shown only while Android does not report it granted
                    val termuxStorage = remember(tick) { app.termux.storageGranted() }
                    if (com.pocketagent.app.termux.TermuxStorage.needsStorageHint(s.sharedStorage, termuxStorage)) {
                        Text(stringResource(R.string.tx_storage_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton(stringResource(R.string.open_termux), { com.pocketagent.app.ui.components.startTermuxStorageSetup(context) }, style = PillStyle.PRIMARY, small = true)
                            PillButton(stringResource(R.string.tx_copy_command), {
                                (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("termux", com.pocketagent.app.termux.TermuxStorage.SETUP_CMD))
                                Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                            }, small = true)
                        }
                        TextButton(onClick = { com.pocketagent.app.ui.components.openTermuxAppInfo(context) }) { Text(stringResource(R.string.tx_termux_app_settings), fontSize = 12.sp) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.tx_shared_ipc))
                            Text(stringResource(R.string.tx_shared_ipc_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(s.termuxSharedIpc, { v -> app.settings.update { it.copy(termuxSharedIpc = v) } })
                    }
                    val pending = remember(tick, s.sharedStorage) { app.projects.countIn(shared = false) }
                    if (s.sharedStorage && pending > 0) PillButton(stringResource(R.string.migrate_n, pending), {
                        scope.launch { val n = app.projects.moveAll(true); Toast.makeText(context, context.getString(R.string.moved_n, n), Toast.LENGTH_SHORT).show(); tick++ }
                    }, style = PillStyle.PRIMARY, small = true)
                }
            }
            WizardStep(6, stringResource(R.string.dev_tools), inst.packages.all { it.ticked }.takeIf { it }) {
                Text(stringResource(R.string.dev_tools_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // state lives in ToolInstaller (app scope + saved to disk): survives leaving this screen
                var picked by remember { mutableStateOf(PackageCommands.DEV_TOOLS.toSet()) }
                LaunchedEffect(active) { if (active != null) app.exec.installer.detect() }
                if (inst.detecting) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pkg_detecting), style = MaterialTheme.typography.labelMedium)
                }
                inst.blocker?.let { err ->
                    InstallBlockerCard(err,
                        onBuiltin = if (app.exec.builtin.available) ({
                            app.settings.update { it.copy(engine = "builtin") }
                            app.exec.installer.dismissBlocker()
                            app.exec.installer.install(inst.packages.filter { !it.ticked && it.name in picked }.map { it.name }, com.pocketagent.app.exec.EngineKind.BUILTIN)
                        }) else null,
                        onDismiss = { app.exec.installer.dismissBlocker() })
                }
                InstallPackageList(inst, picked) { p -> picked = if (p in picked) picked - p else picked + p }
                val todo = inst.packages.filter { !it.ticked && it.name in picked }.map { it.name }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!inst.running) PillButton(stringResource(R.string.install_selected) + if (todo.isNotEmpty()) " (${todo.size})" else "", { app.exec.installer.install(todo) },
                        enabled = todo.isNotEmpty() && active != null, style = PillStyle.PRIMARY, small = true, icon = Icons.Default.PlayArrow)
                    else PillButton(stringResource(R.string.stop), { app.exec.installer.cancel() }, style = PillStyle.DANGER, small = true)
                    if (!inst.running) PillButton(stringResource(R.string.pkg_recheck), { app.exec.installer.detect(force = true) }, enabled = active != null && !inst.detecting, small = true)
                }
                if (inst.running) Text(when (inst.phase) { "preflight" -> stringResource(R.string.pkg_preflight); "update" -> stringResource(R.string.pkg_updating); null -> ""; else -> stringResource(R.string.pkg_installing, inst.phase!!) } +
                    " · " + inst.overallPercent + "%", style = MaterialTheme.typography.labelMedium)
                if (inst.log.isNotEmpty()) InstallLog(inst.log)
            }

            // ---------------------------------------------------------------- built-in Linux
            SectionLabel(stringResource(R.string.engine_builtin) + " · Alpine Linux")
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                val b = app.exec.builtin
                val installed = remember(builtinTick, builtinProgress) { b.installed }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(emoji = "🐧")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.builtin_title), style = MaterialTheme.typography.titleMedium)
                        Text(when {
                            !b.available -> stringResource(R.string.builtin_unavailable, Build.SUPPORTED_ABIS.firstOrNull() ?: "?")
                            installed -> "Alpine " + (b.installedVersion ?: "") + " · " + (remember(builtinTick) { b.sizeBytes() } / 1_048_576) + " MB"
                            else -> stringResource(R.string.builtin_not_installed)
                        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.builtin_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                builtinProgress?.let { Text(it, style = MaterialTheme.typography.labelMedium); LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(stringResource(if (installed) R.string.reinstall else R.string.install), {
                        app.agent.background {
                            val err = try { b.install(); null } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                Toast.makeText(context, err ?: context.getString(R.string.builtin_ready), Toast.LENGTH_LONG).show(); builtinTick++
                            }
                        }
                    }, enabled = b.available && builtinProgress == null, style = PillStyle.PRIMARY, small = true)
                    if (installed) PillButton(stringResource(R.string.test), {
                        app.agent.background { app.exec.run(null, "uname -a; cat /etc/alpine-release; id; pwd", null, 60, engine = EngineKind.BUILTIN, onStart = { linuxRun = it }) }
                    }, small = true)
                    if (installed) PillButton(stringResource(R.string.remove), { scope.launch {
                        // v1.3.4 (EXEC-07): not while a command runs inside it
                        if (!b.uninstall()) android.widget.Toast.makeText(context, R.string.linux_remove_busy, android.widget.Toast.LENGTH_LONG).show()
                        builtinTick++ } }, style = PillStyle.DANGER, small = true)
                }
                linuxRun?.let { Spacer(Modifier.height(8.dp)); LiveOutput(it, maxHeight = 200) }
            }

            // ---------------------------------------------------------------- command options
            SectionLabel(stringResource(R.string.command_options))
            GlassCard(Modifier.fillMaxWidth()) {
                // v1.3.3: command approvals live in Settings → Permissions
                Row(Modifier.fillMaxWidth().clickable { nav.navigate("permissions") }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CheckCircle, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.perm_settings_link), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Chevron()
                }
                GroupDivider()
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.command_timeout) + ": ${s.commandTimeout}s", style = MaterialTheme.typography.titleSmall)
                    Slider(s.commandTimeout.toFloat(), { v -> app.settings.update { it.copy(commandTimeout = (v / 30).toInt() * 30) } }, valueRange = 30f..1800f)
                }
            }
            Text(stringResource(R.string.termux_notes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun runStateLabel(r: RunInfo): String = when (r.state) {
    "running" -> stringResource(R.string.running)
    "done" -> stringResource(R.string.run_done)
    "cancelled" -> stringResource(R.string.run_cancelled)
    "timeout" -> stringResource(R.string.run_timeout)
    else -> stringResource(R.string.run_failed) + (r.exitCode?.let { " · exit $it" } ?: "") + (r.error?.let { " · $it" } ?: "")
}

@Composable
private fun WizardStep(n: Int, title: String, done: Boolean?, content: @Composable ColumnScope.() -> Unit) {
    val g = LocalGlass.current
    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(CircleShape).background(if (done == true) Color(0xFF3DDC97) else g.cardStrong), contentAlignment = Alignment.Center) {
                if (done == true) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
                else Text(n.toString(), style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowRowCompat(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}

// ============================================================ Terminal tab (project)

@Composable
fun TerminalTab(nav: NavController, project: String) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val s by app.settings.state.collectAsStateWithLifecycle()
    val runs by app.exec.runs.collectAsStateWithLifecycle()
    val tickOut by app.exec.tick.collectAsStateWithLifecycle()
    val entries by app.db.chatDao().terminalFor(project).collectAsStateWithLifecycle(emptyList())
    val g = LocalGlass.current
    var cmd by remember { mutableStateOf("") }
    var cwd by remember { mutableStateOf(".") }
    var keep by remember { mutableStateOf(false) }
    var histIdx by remember { mutableIntStateOf(-1) }
    var clearedAt by remember { mutableLongStateOf(0L) }
    var showDiag by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }
    val engine = remember(tick, s.engine, s.termuxConnected) { app.exec.activeEngine() }
    val termuxInstalled = remember(tick) { app.termux.isInstalled() }
    val history = remember(entries) { entries.filter { it.source == "user" }.map { it.command }.distinct() }   // newest first
    val myRuns = runs.filter { it.project == project && it.startedAt > clearedAt }.take(12).reversed()
    val running = runs.filter { it.state == "running" && it.keepRunning }

    LaunchedEffect(Unit) {
        if (!s.execWizardSeen && !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.exec.termuxStatus().ready }) { app.settings.update { it.copy(execWizardSeen = true) }; nav.navigate("execution") }
    }

    fun submit() {
        val c = cmd.trim(); if (c.isEmpty()) return
        cmd = ""; histIdx = -1
        val k = keep
        app.agent.background { app.agent.runInProject(project, c, cwd, null, "user", k) }
    }
    fun histUp() { if (history.isNotEmpty()) { histIdx = (histIdx + 1).coerceAtMost(history.size - 1); cmd = history[histIdx] } }
    fun histDown() { if (histIdx > 0) { histIdx--; cmd = history[histIdx] } else { histIdx = -1; cmd = "" } }

    Column(Modifier.fillMaxSize().imePadding()) {
        // status bar
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                StatusDot(engine != null, when (engine) {
                    EngineKind.TERMUX -> "Termux · bash"
                    EngineKind.BUILTIN -> stringResource(R.string.engine_builtin) + " · sh"
                    null -> stringResource(R.string.engine_none)
                })
            }
            if (termuxInstalled) PillButton(stringResource(R.string.open_in_termux), {
                val p = app.projects.dir(project).absolutePath
                val err = app.termux.openSession(PathMapper.toTermux(p))
                if (err != null) Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            }, small = true, icon = Icons.Default.PlayArrow)
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = { nav.navigate("execution") }) { Icon(Icons.Default.Settings, stringResource(R.string.execution)) }
        }
        if (engine == null) GlassCard(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), padding = PaddingValues(14.dp)) {
            Text(stringResource(R.string.engine_none_body), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            PillButton(stringResource(R.string.set_up_execution), { nav.navigate("execution") }, style = PillStyle.PRIMARY, small = true)
        }
        if (running.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            running.forEach { r ->
                InputChip(selected = true, onClick = { app.exec.stop(r.id) }, label = { Ltr { Text("● ${r.id} · ${r.cmd.take(28)}", fontSize = 11.sp, fontFamily = FontFamily.Monospace) } },
                    trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.stop), Modifier.size(14.dp)) }, shape = CircleShape)
            }
        }
        // console
        val listState = rememberLazyListState()
        LaunchedEffect(myRuns.size, tickOut) { if (myRuns.isNotEmpty()) listState.scrollToItem(myRuns.size - 1) }
        Ltr {
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(20.dp)).background(CodeColors.codeBg)) {
                if (myRuns.isEmpty()) Text(stringResource(R.string.terminal_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(14.dp))
                LazyColumn(state = listState, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(myRuns, key = { it.id }) { r ->
                        val out = remember(r.id, tickOut) { app.exec.output(r.id).takeLast(30_000) }
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("$ ", color = g.accent.secondary, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(r.cmd, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).clickable { cmd = r.cmd })
                                if (r.state == "running") Text("■", color = MaterialTheme.colorScheme.error, modifier = Modifier.clip(CircleShape).clickable { app.exec.stop(r.id) }.padding(horizontal = 8.dp))
                            }
                            if (out.isNotEmpty()) SelectionContainer { Text(ansiAnnotated(out.trimEnd(), g.dark), fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp) }
                            Text(when (r.state) { "running" -> "…"; "done" -> "✓ exit 0"; else -> "✗ " + runStateLabel(r) }, fontSize = 10.sp,
                                color = if (r.state == "done") CodeColors.addedText else if (r.state == "running") MaterialTheme.colorScheme.onSurfaceVariant else CodeColors.removedText, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
        // toolbar
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(keep, { keep = !keep }, label = { Text(stringResource(R.string.keep_running), fontSize = 12.sp) }, shape = CircleShape)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                clipboard.setText(AnnotatedString(myRuns.joinToString("\n") { "$ " + it.cmd + "\n" + Ansi.strip(app.exec.output(it.id)) }))
                Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
            }) { Icon(Icons.Default.Share, stringResource(R.string.copy_output)) }
            IconButton(onClick = { clearedAt = System.currentTimeMillis() }) { Icon(Icons.Default.Delete, stringResource(R.string.clear)) }
            IconButton(onClick = { showDiag = !showDiag }) { Text("🩺") }
            IconButton(onClick = { showHistory = !showHistory }) { Icon(Icons.Default.DateRange, stringResource(R.string.command_history)) }
        }
        AnimatedVisibility(showDiag) { DiagnosticsCard(nav, project, engine != null) }
        AnimatedVisibility(showHistory) {
            LazyColumn(Modifier.heightIn(max = 220.dp).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries.take(50), key = { it.id }) { e -> TerminalEntryCard(e) { cmd = e.command; cwd = e.cwd } }
            }
        }
        // input line
        Ltr {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(24.dp)).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$", color = g.accent.secondary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                        if (cmd.isEmpty()) Text(stringResource(R.string.terminal_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                        BasicTextField(cmd, { cmd = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrect = false), keyboardActions = KeyboardActions(onSend = { submit() }),
                            modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) false
                                else when (ev.key) { Key.DirectionUp -> { histUp(); true }; Key.DirectionDown -> { histDown(); true }; Key.Enter -> { submit(); true }; else -> false }
                            })
                    }
                    IconButton(onClick = { histUp() }, Modifier.size(34.dp)) { Icon(Icons.Default.KeyboardArrowUp, "history up") }
                    IconButton(onClick = { histDown() }, Modifier.size(34.dp)) { Icon(Icons.Default.KeyboardArrowDown, "history down") }
                    SendButton(enabled = cmd.isNotBlank() && engine != null, running = false) { submit() }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("cwd ", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                    BasicTextField(cwd, { cwd = it }, singleLine = true, textStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsCard(nav: NavController, project: String, ready: Boolean) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val root = remember(project) { app.projects.dir(project) }
    var diag by remember { mutableStateOf(ProjectConfig.get(root, "diagnostics") ?: "") }
    val guessed = remember(project) { ProjectConfig.guessDiagnostics(root) }
    var fixMsg by remember { mutableStateOf<String?>(null) }
    var fixing by remember { mutableStateOf(false) }
    GlassCard(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth(), padding = PaddingValues(14.dp)) {
        Text("🩺 " + stringResource(R.string.diagnostics), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.diagnostics_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        Ltr {
            OutlinedTextField(diag, { diag = it }, placeholder = { Text(guessed ?: "npm run lint", maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), singleLine = true, shape = RoundedCornerShape(16.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PillButton(stringResource(R.string.save), { ProjectConfig.set(root, "diagnostics", diag.trim()); Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show() }, small = true)
            PillButton(stringResource(R.string.run), {
                val c = app.agent.diagnosticsCommand(project)
                if (c != null) app.agent.background { app.agent.runInProject(project, c, ".", null, "diagnostics") }
            }, enabled = ready, small = true)
            PillButton(if (fixing) "…" else "✨ " + stringResource(R.string.fix_errors), {
                fixing = true
                scope.launch {
                    val (id, m) = app.agent.fixErrors(project)
                    fixing = false; fixMsg = m
                    if (id != null) nav.navigate(Routes.chat(id))
                }
            }, enabled = ready && !fixing, style = PillStyle.PRIMARY, small = true)
        }
        fixMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun TerminalEntryCard(e: TerminalEntry, onRerun: () -> Unit) {
    var open by remember(e.id) { mutableStateOf(false) }
    val ok = e.exitCode == 0 && e.error == null
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp, onClick = { open = !open }) {
        Column(Modifier.padding(10.dp)) {
            Ltr {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when { e.running -> "⏳"; ok -> "✓"; else -> "✗" }, color = if (ok || e.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Text("$ " + e.command, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRerun, contentPadding = PaddingValues(4.dp)) { Text("↻") }
                }
            }
            Text("${e.source} · ${e.cwd} · " + (e.exitCode?.let { "exit $it · " } ?: "") + "${e.durationMs} ms · " +
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.startedAt)), fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
            if (open) CodeBlock(CmdResult(e.stdout, e.stderr, e.exitCode, e.error).render(), maxChars = 30_000)
        }
    }
}
