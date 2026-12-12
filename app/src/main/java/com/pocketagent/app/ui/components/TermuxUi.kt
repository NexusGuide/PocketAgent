package com.pocketagent.app.ui.components

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.util.BgTip
import com.pocketagent.app.R
import com.pocketagent.app.exec.InstallSession
import com.pocketagent.app.exec.PkgState
import com.pocketagent.app.service.BackgroundHelper
import com.pocketagent.app.termux.TermuxIssue
import com.pocketagent.app.termux.TermuxIssues
import com.pocketagent.app.termux.TermuxRunner
import com.pocketagent.app.ui.screens.ansiAnnotated
import com.pocketagent.app.ui.screens.OnResume
import com.pocketagent.app.ui.theme.CodeColors
import com.pocketagent.app.ui.theme.LocalGlass
import kotlinx.coroutines.delay

/** A command with a copy button (for pasting into Termux). */
@Composable
fun CopyCommand(cmd: String) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Ltr {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CodeColors.codeBg).padding(start = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            SelectionContainer(Modifier.weight(1f).padding(vertical = 8.dp)) { Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp) }
            IconButton(onClick = { clipboard.setText(AnnotatedString(cmd)); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() }) {
                Icon(painterResource(R.drawable.ic_line_copy), stringResource(R.string.copy), Modifier.size(16.dp))
            }
        }
    }
}

/** Short (one-line) title of a Termux problem. */
fun termuxIssueTitle(issue: TermuxIssue): Int = when (issue) {
    TermuxIssue.ALLOW_EXTERNAL_APPS -> R.string.tx_issue_props
    TermuxIssue.PERMISSION -> R.string.tx_issue_perm
    TermuxIssue.NOT_INSTALLED -> R.string.tx_issue_missing
    TermuxIssue.NOT_STARTED -> R.string.tx_issue_not_started
    TermuxIssue.STORAGE -> R.string.tx_issue_storage
    TermuxIssue.NOT_RUNNING -> R.string.tx_issue_not_running
    TermuxIssue.NOT_BOOTSTRAPPED -> R.string.tx_issue_bootstrap
}

/**
 * v1.3.2: Termux storage fix — runs `termux-setup-storage` in a visible Termux session (RUN_COMMAND background=false) so
 * Android shows Termux's "Files and media" dialog; if that cannot start, copies the command and opens Termux.
 */
fun startTermuxStorageSetup(context: android.content.Context) {
    val err = PocketAgentApp.instance.termux.runSetupStorage()
    if (err != null) {
        (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("termux", TermuxIssues.STORAGE_CMD))
        context.packageManager.getLaunchIntentForPackage(TermuxRunner.PKG)?.let { runCatching { context.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        Toast.makeText(context, R.string.tx_storage_cmd_copied, Toast.LENGTH_LONG).show()
    }
}

/** Termux's app-info page (Permissions → Files and media → Allow). */
fun openTermuxAppInfo(context: android.content.Context) {
    runCatching { context.startActivity(BackgroundHelper.appDetails(TermuxRunner.PKG).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * v1.3.2: compact one-line chat banner (icon + short text + Fix + ×) attached to the run whose command failed; Fix opens a
 * bottom sheet with the full steps (and, only for "Termux never answered", the battery tip).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TermuxChatBanner(issue: TermuxIssue, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    var sheet by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.error.copy(alpha = 0.10f)).clickable { sheet = true }
        .padding(start = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_line_alert), null, Modifier.size(15.dp), tint = cs.error)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(termuxIssueTitle(issue)), style = MaterialTheme.typography.bodySmall, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextButton(onClick = { sheet = true }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(stringResource(R.string.tx_fix), fontSize = 12.sp) }
        IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(15.dp)) }
    }
    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 24.dp)) {
            TermuxFixCard(issue, showBatteryTip = true)
        }
    }
}

/** Guide card for a recognized Termux RUN_COMMAND problem, with the exact fix. */
@Composable
fun TermuxFixCard(issue: TermuxIssue, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null, showBatteryTip: Boolean = true) {
    val context = LocalContext.current
    val app = PocketAgentApp.instance
    val settingsState by app.settings.state.collectAsStateWithLifecycle()
    val reqPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) onDismiss?.invoke() }
    val cs = MaterialTheme.colorScheme
    GlassCard(modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_line_alert), null, Modifier.size(18.dp), tint = cs.error)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(termuxIssueTitle(issue)), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(16.dp)) }
            }
            when (issue) {
                TermuxIssue.ALLOW_EXTERNAL_APPS, TermuxIssue.NOT_STARTED -> {
                    Text(stringResource(R.string.tx_fix_props_body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    CopyCommand(TermuxIssues.FIX_CMD)
                }
                TermuxIssue.STORAGE -> {
                    Text(stringResource(R.string.tx_fix_storage_body3), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    CopyCommand(TermuxIssues.STORAGE_CMD)
                    Text(stringResource(R.string.tx_fix_storage_alt), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                TermuxIssue.PERMISSION -> Text(stringResource(R.string.termux_perm_desc), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                TermuxIssue.NOT_INSTALLED -> Text(stringResource(R.string.termux_missing), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                TermuxIssue.NOT_RUNNING -> Text(stringResource(R.string.tx_fix_not_running_body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                TermuxIssue.NOT_BOOTSTRAPPED -> Text(stringResource(R.string.tx_fix_bootstrap_body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (issue) {
                    TermuxIssue.PERMISSION -> {
                        PillButton(stringResource(R.string.grant), { reqPerm.launch(TermuxRunner.PERMISSION) }, style = PillStyle.PRIMARY, small = true)
                        PillButton(stringResource(R.string.tx_app_info), { runCatching { context.startActivity(BackgroundHelper.appDetails(context.packageName).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }, small = true)
                    }
                    TermuxIssue.NOT_INSTALLED -> PillButton("F-Droid ↗", { openUrl(context, com.pocketagent.app.exec.TermuxCheck.FDROID_URL) }, style = PillStyle.PRIMARY, small = true)
                    TermuxIssue.STORAGE -> {
                        PillButton(stringResource(R.string.open_termux), { startTermuxStorageSetup(context) }, style = PillStyle.PRIMARY, small = true)
                        PillButton(stringResource(R.string.tx_copy_command), {
                            (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText("termux", TermuxIssues.STORAGE_CMD))
                            Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                        }, small = true)
                    }
                    else -> PillButton(stringResource(R.string.open_termux), { context.packageManager.getLaunchIntentForPackage(TermuxRunner.PKG)?.let { context.startActivity(it) } }, style = PillStyle.PRIMARY, small = true)
                }
                if (issue == TermuxIssue.ALLOW_EXTERNAL_APPS || issue == TermuxIssue.NOT_STARTED) PillButton(stringResource(R.string.test_connection), {
                    app.agent.background { val r = app.exec.testTermux(); if (r.error == null) app.exec.termuxIssue.value = null }
                }, small = true)
            }
            if (issue == TermuxIssue.STORAGE) TextButton(onClick = { openTermuxAppInfo(context) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(stringResource(R.string.tx_termux_app_settings), fontSize = 12.sp)
            }
            // v1.3.2: battery tip only when Termux never answered / never started the command (never for storage), until "Already done"
            if (showBatteryTip && com.pocketagent.app.termux.TermuxBanner.showBatteryTip(issue, settingsState.termuxBatteryTipDone)) XiaomiTermuxTip()
        }
    }
}

/** Xiaomi / Redmi / POCO: MIUI & HyperOS freeze Termux in the background unless its battery saver is off. */
@Composable
fun XiaomiTermuxTip() {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("🔋 " + stringResource(R.string.tx_xiaomi_title, BackgroundHelper.romLabel ?: "MIUI / HyperOS"), style = MaterialTheme.typography.labelLarge)
        Text(stringResource(R.string.tx_xiaomi_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(stringResource(R.string.tx_xiaomi_open), { BackgroundHelper.openAppBattery(context, TermuxRunner.PKG, "Termux") }, small = true)
            // v1.3.2: Android can't read another app's HyperOS battery setting, so the user confirms it once
            TextButton(onClick = { PocketAgentApp.instance.settings.update { it.copy(termuxBatteryTipDone = true) } }) { Text(stringResource(R.string.tx_battery_done), fontSize = 12.sp) }
        }
    }
}

/** Shown in an agent chat while the app is still battery-optimized, until dismissed (×, persisted). */
@Composable
fun BackgroundTipCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = PocketAgentApp.instance
    val st by app.settings.state.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }   // re-check when the user comes back from the system dialog / settings
    val batteryOk = remember(tick) { BackgroundHelper.ignoringBatteryOptimizations(context) }
    if (!BgTip.shouldShow(st.bgTipDismissed, batteryOk)) return
    GlassCard(modifier.fillMaxWidth(), radius = 16.dp) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.bg_tip), style = MaterialTheme.typography.bodySmall)
                if (BgTip.showAutostartLink(BackgroundHelper.isXiaomi)) Text(stringResource(R.string.bg_tip_autostart_link), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp).clickable {
                        if (!BackgroundHelper.openAutostart(context)) Toast.makeText(context, R.string.bg_autostart_manual, Toast.LENGTH_LONG).show()
                    })
            }
            PillButton(stringResource(R.string.bg_tip_allow), { BackgroundHelper.requestIgnoreBatteryOptimizations(context) }, style = PillStyle.PRIMARY, small = true)
            IconButton(onClick = { app.settings.update { it.copy(bgTipDismissed = true) } }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(16.dp)) }
        }
    }
}

/** Dev-tools list with a percentage and a tick per package (state lives in ToolInstaller, not here). */
@Composable
fun InstallPackageList(st: InstallSession, picked: Set<String>, onToggle: (String) -> Unit) {
    val g = LocalGlass.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        st.packages.forEach { p ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(g.card).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val checkable = !p.ticked && !st.running
                Checkbox(p.name in picked && !p.ticked, { onToggle(p.name) }, enabled = checkable, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Ltr { Text(p.name, fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                    when (p.status) {
                        PkgState.INSTALLING, PkgState.QUEUED -> LinearProgressIndicator(progress = { p.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).clip(CircleShape))
                        PkgState.FAILED -> Text(p.error ?: stringResource(R.string.run_failed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
                        PkgState.INSTALLED -> Text(stringResource(R.string.pkg_already), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.width(8.dp))
                when {
                    p.ticked -> Box(Modifier.size(24.dp).clip(CircleShape).background(Color(0xFF3DDC97)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                    p.status == PkgState.INSTALLING -> Ltr { Text("${p.percent}%", style = MaterialTheme.typography.labelMedium, color = g.accent.primary) }
                    p.status == PkgState.QUEUED -> Text("…", style = MaterialTheme.typography.labelMedium)
                    p.status == PkgState.FAILED -> Text("✗", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Install log: whole lines, wrapped (never cut at the edge), scrollable, follows new output. */
@Composable
fun InstallLog(text: String, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    val sc = rememberScrollState()
    LaunchedEffect(text.length) { delay(30); sc.scrollTo(sc.maxValue) }
    Ltr {
        Box(modifier.fillMaxWidth().heightIn(max = 280.dp).clip(RoundedCornerShape(14.dp)).background(CodeColors.codeBg).verticalScroll(sc)) {
            SelectionContainer {
                Text(ansiAnnotated(text.ifEmpty { "…" }, g.dark), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, softWrap = true,
                    modifier = Modifier.fillMaxWidth().padding(10.dp))
            }
        }
    }
}

/** Battery / Autostart / notification permission rows (Settings → Background). */
@Composable
fun BackgroundSettingsContent() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }
    val ignoring = remember(tick) { BackgroundHelper.ignoringBatteryOptimizations(context) }
    val notif = remember(tick) { com.pocketagent.app.service.AgentService.canNotify(context) }
    val reqNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    var explain by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
            Text(stringResource(R.string.bg_battery_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.bg_battery_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            StatusDot(ignoring, stringResource(if (ignoring) R.string.bg_battery_ok else R.string.bg_battery_off))
            if (!ignoring) { Spacer(Modifier.height(8.dp)); PillButton(stringResource(R.string.bg_battery_allow), { explain = true }, style = PillStyle.PRIMARY, small = true) }
        }
        if (BackgroundHelper.isXiaomi) GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
            Text(stringResource(R.string.bg_autostart_title, BackgroundHelper.romLabel ?: "MIUI / HyperOS"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.bg_autostart_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(R.string.bg_autostart_open), {
                    PocketAgentApp.instance.settings.update { it.copy(autostartOpened = true) }
                    if (!BackgroundHelper.openAutostart(context)) Toast.makeText(context, R.string.bg_autostart_manual, Toast.LENGTH_LONG).show()
                }, style = PillStyle.PRIMARY, small = true)
                PillButton(stringResource(R.string.tx_xiaomi_open), { BackgroundHelper.openAppBattery(context, context.packageName, context.getString(R.string.app_name)) }, small = true)
            }
        }
        GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
            Text(stringResource(R.string.notifications), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.bg_notif_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            StatusDot(notif, stringResource(if (notif) R.string.bg_notif_ok else R.string.bg_notif_off))
            if (!notif && Build.VERSION.SDK_INT >= 33) { Spacer(Modifier.height(8.dp)); PillButton(stringResource(R.string.grant), { reqNotif.launch(Manifest.permission.POST_NOTIFICATIONS) }, style = PillStyle.PRIMARY, small = true) }
        }
        if (com.pocketagent.app.PocketAgentApp.instance.termux.isInstalled() && !com.pocketagent.app.PocketAgentApp.instance.settings.state.collectAsStateWithLifecycle().value.termuxBatteryTipDone)
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) { XiaomiTermuxTip() }
    }
    if (explain) AlertDialog(onDismissRequest = { explain = false }, title = { Text(stringResource(R.string.bg_battery_title)) },
        text = { Text(stringResource(R.string.bg_battery_explain)) },
        confirmButton = { TextButton(onClick = { explain = false; BackgroundHelper.requestIgnoreBatteryOptimizations(context) }) { Text(stringResource(R.string.bg_battery_allow)) } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text(stringResource(R.string.cancel)) } })
}


/**
 * v1.2 "Termux check": every condition RUN_COMMAND needs, each with its own ✓ / ✗ / ? and a fix button — instead of one
 * generic "Termux did not start the command" message.
 */
@Composable
fun TermuxDoctorCard(onRunCheck: () -> Unit, checking: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = PocketAgentApp.instance
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var tick by remember { mutableIntStateOf(0) }
    OnResume { tick++ }
    val reqPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val issue by app.exec.termuxIssue.collectAsStateWithLifecycle()
    val s by app.settings.state.collectAsStateWithLifecycle()
    val st = remember(tick, s.termuxConnected) { app.exec.termuxStatus() }
    // v1.3.2: HyperOS "No restrictions" is not visible to other apps → never report ✗ from this read alone
    val battery = remember(tick, s.termuxBatteryTipDone) { if (s.termuxBatteryTipDone) true else runCatching { BackgroundHelper.ignoringBatteryOptimizations(context, TermuxRunner.PKG) }.getOrNull()?.takeIf { it } }
    val termuxStorage = remember(tick) { app.termux.storageGranted() }
    val overlay = remember(tick) { termuxOverlayAllowed(context) }
    val checks = com.pocketagent.app.termux.TermuxDoctor.evaluate(st.kind != com.pocketagent.app.exec.TermuxCheck.Kind.MISSING, st.kind == com.pocketagent.app.exec.TermuxCheck.Kind.PLAY_STORE,
        st.permission, st.connected, issue, battery, overlay, termuxStorage, storageNeeded = s.sharedStorage)
    val cs = MaterialTheme.colorScheme
    fun openTermux() { context.packageManager.getLaunchIntentForPackage(TermuxRunner.PKG)?.let { runCatching { context.startActivity(it) } } }
    fun termuxInfo() { runCatching { context.startActivity(BackgroundHelper.appDetails(TermuxRunner.PKG).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    GlassCard(modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tx_check_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (checking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else PillButton(stringResource(R.string.tx_check_run), onRunCheck, small = true, enabled = st.permission)
            }
            checks.forEach { (c, ok) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when (ok) { true -> "✓"; false -> "✗"; null -> "?" }, color = when (ok) { true -> Color(0xFF3DDC97); false -> cs.error; null -> cs.outline },
                        fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
                    Text(stringResource(when (c) {
                        com.pocketagent.app.termux.TermuxDoctor.Check.INSTALLED -> R.string.tx_chk_installed
                        com.pocketagent.app.termux.TermuxDoctor.Check.PERMISSION -> R.string.tx_chk_permission
                        com.pocketagent.app.termux.TermuxDoctor.Check.VISIBILITY -> R.string.tx_chk_visibility
                        com.pocketagent.app.termux.TermuxDoctor.Check.ALLOW_EXTERNAL_APPS -> R.string.tx_chk_props
                        com.pocketagent.app.termux.TermuxDoctor.Check.BOOTSTRAP -> R.string.tx_chk_bootstrap
                        com.pocketagent.app.termux.TermuxDoctor.Check.STORAGE -> R.string.tx_chk_storage
                        com.pocketagent.app.termux.TermuxDoctor.Check.BACKGROUND -> R.string.tx_chk_background
                        com.pocketagent.app.termux.TermuxDoctor.Check.OVERLAY -> R.string.tx_chk_overlay
                    }), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (ok != true) when (c) {
                        com.pocketagent.app.termux.TermuxDoctor.Check.INSTALLED -> TextButton(onClick = { openUrl(context, com.pocketagent.app.exec.TermuxCheck.FDROID_URL) }) { Text("F-Droid", fontSize = 12.sp) }
                        com.pocketagent.app.termux.TermuxDoctor.Check.PERMISSION -> Row {
                            TextButton(onClick = { reqPerm.launch(TermuxRunner.PERMISSION) }) { Text(stringResource(R.string.grant), fontSize = 12.sp) }
                            TextButton(onClick = { runCatching { context.startActivity(BackgroundHelper.appDetails(context.packageName).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text(stringResource(R.string.tx_app_info), fontSize = 12.sp) }
                        }
                        com.pocketagent.app.termux.TermuxDoctor.Check.ALLOW_EXTERNAL_APPS -> Row {
                            TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(TermuxIssues.FIX_CMD)); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show() }) { Text(stringResource(R.string.copy), fontSize = 12.sp) }
                            TextButton(onClick = { openTermux() }) { Text(stringResource(R.string.open_termux), fontSize = 12.sp) }
                        }
                        com.pocketagent.app.termux.TermuxDoctor.Check.BOOTSTRAP -> TextButton(onClick = { openTermux() }) { Text(stringResource(R.string.open_termux), fontSize = 12.sp) }
                        com.pocketagent.app.termux.TermuxDoctor.Check.STORAGE -> TextButton(onClick = { startTermuxStorageSetup(context) }) { Text(stringResource(R.string.tx_fix), fontSize = 12.sp) }
                        com.pocketagent.app.termux.TermuxDoctor.Check.BACKGROUND -> TextButton(onClick = { BackgroundHelper.openAppBattery(context, TermuxRunner.PKG, "Termux") }) { Text(stringResource(R.string.tx_fix), fontSize = 12.sp) }
                        com.pocketagent.app.termux.TermuxDoctor.Check.OVERLAY -> TextButton(onClick = { termuxInfo() }) { Text(stringResource(R.string.tx_fix), fontSize = 12.sp) }
                        else -> {}
                    }
                }
            }
            if (checks[com.pocketagent.app.termux.TermuxDoctor.Check.ALLOW_EXTERNAL_APPS] != true) CopyCommand(TermuxIssues.FIX_CMD)
        }
    }
}

/** Whether Termux may "display over other apps" (needed to start from the background on Android 10+); null if it cannot be read. */
fun termuxOverlayAllowed(context: android.content.Context): Boolean? = try {
    if (Build.VERSION.SDK_INT < 29) null else {
        val uid = context.packageManager.getApplicationInfo(TermuxRunner.PKG, 0).uid
        val ops = context.getSystemService(android.content.Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, TermuxRunner.PKG) == android.app.AppOpsManager.MODE_ALLOWED
    }
} catch (_: Throwable) { null }

/** One card when the dev-tools install could not even start: the failing condition, its fix, the raw error, and the built-in Linux fallback. */
@Composable
fun InstallBlockerCard(error: String, onBuiltin: (() -> Unit)?, onDismiss: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val issue = TermuxIssues.detect(error) ?: TermuxIssue.NOT_RUNNING
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TermuxFixCard(issue, onDismiss = onDismiss)
        Text((if (open) "▾ " else "▸ ") + stringResource(R.string.net_details), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(2.dp))
        if (open) Ltr { Text(TermuxIssues.details(error) ?: error, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (onBuiltin != null) PillButton(stringResource(R.string.tx_install_builtin_instead), onBuiltin, small = true)
    }
}
