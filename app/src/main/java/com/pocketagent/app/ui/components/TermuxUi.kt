package com.pocketagent.app.ui.components

import android.Manifest
import android.os.Build
import android.widget.Toast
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

/** Guide card for a recognized Termux RUN_COMMAND problem, with the exact fix. */
@Composable
fun TermuxFixCard(issue: TermuxIssue, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    val context = LocalContext.current
    val app = PocketAgentApp.instance
    val reqPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) onDismiss?.invoke() }
    val cs = MaterialTheme.colorScheme
    GlassCard(modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_line_alert), null, Modifier.size(18.dp), tint = cs.error)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(when (issue) {
                    TermuxIssue.ALLOW_EXTERNAL_APPS -> R.string.tx_issue_props
                    TermuxIssue.PERMISSION -> R.string.tx_issue_perm
                    TermuxIssue.NOT_INSTALLED -> R.string.tx_issue_missing
                    TermuxIssue.NOT_STARTED -> R.string.tx_issue_not_started
                    TermuxIssue.STORAGE -> R.string.tx_issue_storage
                }), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, stringResource(R.string.close), Modifier.size(16.dp)) }
            }
            when (issue) {
                TermuxIssue.ALLOW_EXTERNAL_APPS, TermuxIssue.NOT_STARTED -> {
                    Text(stringResource(R.string.tx_fix_props_body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    CopyCommand(TermuxIssues.FIX_CMD)
                }
                TermuxIssue.STORAGE -> {
                    Text(stringResource(R.string.tx_fix_storage_body), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    CopyCommand(TermuxIssues.STORAGE_CMD)
                }
                TermuxIssue.PERMISSION -> Text(stringResource(R.string.termux_perm_desc), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                TermuxIssue.NOT_INSTALLED -> Text(stringResource(R.string.termux_missing), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (issue) {
                    TermuxIssue.PERMISSION -> PillButton(stringResource(R.string.grant), { reqPerm.launch(TermuxRunner.PERMISSION) }, style = PillStyle.PRIMARY, small = true)
                    TermuxIssue.NOT_INSTALLED -> PillButton("F-Droid ↗", { openUrl(context, com.pocketagent.app.exec.TermuxCheck.FDROID_URL) }, style = PillStyle.PRIMARY, small = true)
                    else -> PillButton(stringResource(R.string.open_termux), { context.packageManager.getLaunchIntentForPackage(TermuxRunner.PKG)?.let { context.startActivity(it) } }, style = PillStyle.PRIMARY, small = true)
                }
                if (issue == TermuxIssue.ALLOW_EXTERNAL_APPS || issue == TermuxIssue.NOT_STARTED) PillButton(stringResource(R.string.test_connection), {
                    app.agent.background { val r = app.exec.testTermux(); if (r.error == null) app.exec.termuxIssue.value = null }
                }, small = true)
            }
            if (issue == TermuxIssue.NOT_STARTED || BackgroundHelper.isXiaomi) XiaomiTermuxTip()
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
        PillButton(stringResource(R.string.tx_xiaomi_open), { BackgroundHelper.openAppBattery(context, TermuxRunner.PKG, "Termux") }, small = true)
    }
}

/** Shown in an agent chat while it runs, until dismissed: let the app keep working when closed. */
@Composable
fun BackgroundTipCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = PocketAgentApp.instance
    val st by app.settings.state.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    // re-check on every resume: battery exemption is readable; autostart (MIUI/HyperOS) is not, so coming back from
    // its settings page counts as done
    OnResume {
        tick++
        val s = app.settings.state.value
        if (s.autostartOpened) app.settings.update { it.copy(autostartOpened = false, autostartDone = BgTip.autostartDoneAfterResume(true, it.autostartDone)) }
    }
    val batteryOk = remember(tick) { BackgroundHelper.ignoringBatteryOptimizations(context) }
    val needsAutostart = BackgroundHelper.isXiaomi
    if (!BgTip.shouldShow(st.bgTipDismissed, batteryOk, needsAutostart, st.autostartDone)) return
    val action = BgTip.next(batteryOk, needsAutostart, st.autostartDone)
    GlassCard(modifier.fillMaxWidth(), radius = 16.dp) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (action == BgTip.Action.AUTOSTART) R.string.bg_tip_autostart else R.string.bg_tip), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            PillButton(stringResource(R.string.bg_tip_allow), {
                if (action == BgTip.Action.BATTERY) BackgroundHelper.requestIgnoreBatteryOptimizations(context)
                else { app.settings.update { it.copy(autostartOpened = true) }; BackgroundHelper.openAutostart(context) }
            }, style = PillStyle.PRIMARY, small = true)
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
        if (com.pocketagent.app.PocketAgentApp.instance.termux.isInstalled()) GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) { XiaomiTermuxTip() }
    }
    if (explain) AlertDialog(onDismissRequest = { explain = false }, title = { Text(stringResource(R.string.bg_battery_title)) },
        text = { Text(stringResource(R.string.bg_battery_explain)) },
        confirmButton = { TextButton(onClick = { explain = false; BackgroundHelper.requestIgnoreBatteryOptimizations(context) }) { Text(stringResource(R.string.bg_battery_allow)) } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text(stringResource(R.string.cancel)) } })
}
