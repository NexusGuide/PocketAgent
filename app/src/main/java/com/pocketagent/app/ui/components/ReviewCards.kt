package com.pocketagent.app.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.agent.Review
import com.pocketagent.app.git.GhErrors
import com.pocketagent.app.git.PrComments
import com.pocketagent.app.ui.screens.FullDialog
import com.pocketagent.app.ui.screens.UnifiedDiffView
import kotlinx.coroutines.launch

/** Colour of a review severity (same palette as the risk chips). */
@Composable
fun severityColor(s: Review.Severity): Color = when (s) {
    Review.Severity.HIGH -> MaterialTheme.colorScheme.error
    Review.Severity.MEDIUM -> Color(0xFFE0A030)
    Review.Severity.LOW -> Color(0xFF5AA9FF)
}

@Composable
private fun severityLabel(s: Review.Severity) = stringResource(when (s) {
    Review.Severity.HIGH -> R.string.review_sev_high
    Review.Severity.MEDIUM -> R.string.review_sev_medium
    Review.Severity.LOW -> R.string.review_sev_low
})

@Composable
private fun SevChip(s: Review.Severity, n: Int) {
    val c = severityColor(s)
    Row(Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(5.dp))
        Text(severityLabel(s) + " " + n, color = c, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * v1.4 batch 3: the findings of one review run — a compact card: header with scope and per-severity counts, then the
 * findings grouped by severity. Each row shows its title and file:line; tapping opens the explanation, the suggested fix
 * and «درستش کن / Fix» (an Agent step scoped to that finding) and «رد کن / Dismiss». Dismissed ones fold into one line.
 */
@Composable
fun ReviewFindingsCard(chatId: Long, sessionId: String, running: Boolean) {
    val app = PocketAgentApp.instance
    val version by app.agent.reviews.version.collectAsStateWithLifecycle()
    val session = remember(version, chatId, sessionId) { app.agent.reviews.get(chatId, sessionId) } ?: return
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    val groups = remember(session) { Review.group(session.findings) }
    val dismissed = session.findings.filter { it.status == Review.Status.DISMISSED }
    var showDismissed by rememberSaveable(sessionId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.card).border(1.dp, g.stroke, RoundedCornerShape(16.dp))
        .animateContentSize().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(g.accent.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_line_search), null, Modifier.size(16.dp), tint = g.accent.primary)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (session.auto) R.string.review_card_title_auto else R.string.review_card_title), style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1)
                Text(if (session.scope == Review.Scope.BRANCH.key) stringResource(R.string.review_scope_branch_short, session.branch ?: "HEAD", session.base ?: "main")
                    else stringResource(R.string.review_scope_working_short), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val counts = Review.counts(session.findings)
        if (groups.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_line_check), null, Modifier.size(16.dp), tint = Color(0xFF3DDC97))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (dismissed.isEmpty()) R.string.review_no_findings else R.string.review_all_dismissed), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        } else {
            FlowRowCompat(spacing = 6.dp) { Review.Severity.entries.forEach { s -> counts[s]?.takeIf { it > 0 }?.let { SevChip(s, it) } } }
            groups.forEach { (sev, list) ->
                Text(severityLabel(sev), style = MaterialTheme.typography.labelSmall, color = severityColor(sev), modifier = Modifier.padding(top = 2.dp))
                list.forEach { f -> FindingRow(chatId, sessionId, f, running) }
            }
        }
        if (dismissed.isNotEmpty()) {
            Text(pluralStringResource(R.plurals.review_dismissed_n, dismissed.size, dismissed.size) + if (showDismissed) " ▴" else " ▾",
                style = MaterialTheme.typography.labelSmall, color = cs.outline, modifier = Modifier.clickable { showDismissed = !showDismissed }.padding(vertical = 2.dp))
            if (showDismissed) dismissed.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.title, style = MaterialTheme.typography.bodySmall, color = cs.outline, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = { app.agent.dismissFinding(chatId, sessionId, f.id, restore = true) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(stringResource(R.string.review_restore), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun FindingRow(chatId: Long, sessionId: String, f: Review.Finding, running: Boolean) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val g = LocalGlass.current
    var open by rememberSaveable(sessionId + f.id) { mutableStateOf(false) }
    val color = severityColor(f.sev)
    val fixing = f.status == Review.Status.FIXING && running
    val fixed = f.status == Review.Status.FIXED
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(g.cardStrong).clickable { open = !open }) {
        Row(Modifier.height(IntrinsicSize.Min).fillMaxWidth()) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(color))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.title, style = MaterialTheme.typography.bodyMedium.forContent(f.title), color = if (fixed) cs.onSurfaceVariant else cs.onSurface,
                        maxLines = if (open) 4 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    when {
                        fixing -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        fixed -> Text("✓ " + stringResource(R.string.review_fixed), fontSize = 11.sp, color = Color(0xFF3DDC97))
                    }
                }
                Ltr { Text(f.file + ":" + f.lines, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                AnimatedVisibility(open) {
                    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(f.explanation, style = MaterialTheme.typography.bodySmall.forContent(f.explanation), color = cs.onSurface)
                        if (f.fix.isNotBlank()) {
                            Text(stringResource(R.string.review_suggested_fix), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            MarkdownText(f.fix)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            PillButton(stringResource(R.string.review_fix), {
                                if (!app.agent.fixFinding(chatId, sessionId, f.id)) Toast.makeText(context, R.string.review_busy, Toast.LENGTH_SHORT).show()
                            }, style = PillStyle.PRIMARY, small = true, enabled = !running && !fixed)
                            PillButton(stringResource(R.string.review_dismiss), { app.agent.dismissFinding(chatId, sessionId, f.id) }, style = PillStyle.GHOST, small = true, enabled = !fixing)
                        }
                    }
                }
            }
        }
    }
}

/**
 * v1.4 batch 3: after the agent addressed a PR's review comments — what pushing would send (commits, files, the diff behind
 * «نمایش تغییرات») and «پوش به PR» with a confirm step. Uncommitted files are pointed out (they would not be pushed).
 */
@Composable
fun PrPushCard(chatId: Long, t: PrComments.Target, running: Boolean) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    val entries by app.agent.prResolves.entries.collectAsStateWithLifecycle()
    val pushed = entries.lastOrNull { it.chatId == chatId }?.pushed == true
    var reload by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<Triple<com.pocketagent.app.git.GitService.RangeDiff, Int, String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var showDiff by remember { mutableStateOf(false) }
    val fa = uiLang() == com.pocketagent.app.util.UiLang.FA
    LaunchedEffect(reload, running, pushed) { if (!running) preview = try { app.agent.prPushPreview(chatId) } catch (e: Exception) { error = e.message; null } }
    val rd = preview?.first
    val files = remember(rd) { rd?.diff?.let { Review.filesIn(it) } ?: emptyList() }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.card).border(1.dp, g.stroke, RoundedCornerShape(16.dp))
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(g.accent.secondary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_line_git_pr), null, Modifier.size(16.dp), tint = g.accent.secondary)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (pushed) R.string.pr_push_done else R.string.pr_push_title, t.number), style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1)
                Ltr { Text(t.branch, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        when {
            rd == null && error == null && !running -> LinearProgressIndicator(Modifier.fillMaxWidth())
            rd != null && rd.commits.isEmpty() && !pushed -> Text(stringResource(R.string.pr_push_nothing), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            rd != null && !pushed -> {
                Text(pluralStringResource(R.plurals.pr_push_summary, rd.commits.size, rd.commits.size, files.size), style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
                Ltr { Column { rd.commits.take(5).forEach { Text("• $it", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) } } }
            }
        }
        preview?.let { (_, dirty, branch) ->
            if (!pushed && dirty > 0) Text(stringResource(R.string.pr_push_dirty, dirty), style = MaterialTheme.typography.labelSmall, color = Color(0xFFE0A030))
            if (!pushed && branch != t.branch) Text(stringResource(R.string.pr_push_wrong_branch, branch), style = MaterialTheme.typography.labelSmall, color = cs.error)
        }
        error?.let { Text("⚠ $it", style = MaterialTheme.typography.labelSmall, color = cs.error) }
        if (!pushed && rd != null && rd.commits.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(stringResource(R.string.pr_view_diff), { showDiff = true }, style = PillStyle.GHOST, small = true)
            PillButton(stringResource(R.string.pr_push_button), { confirm = true }, style = PillStyle.PRIMARY, small = true,
                enabled = !busy && !running && preview?.third == t.branch)
        }
    }
    if (showDiff && rd != null) FullDialog("${t.branch} → origin", onDismiss = { showDiff = false }) { UnifiedDiffView(rd.diff.lines()) }
    if (confirm) ConfirmDialog(stringResource(R.string.pr_push_confirm_title), stringResource(R.string.pr_push_confirm_body, t.branch, t.number), stringResource(R.string.pr_push_button),
        onConfirm = {
            confirm = false; busy = true
            scope.launch {
                try { app.agent.pushPrBranch(chatId); error = null; Toast.makeText(context, R.string.pr_pushed_toast, Toast.LENGTH_SHORT).show() }
                catch (e: Exception) { error = GhErrors.text(GhErrors.classify(e), fa).takeIf { e is com.pocketagent.app.git.GhHttpException } ?: (e.message ?: e.javaClass.simpleName) }
                busy = false; reload++
            }
        }, onDismiss = { confirm = false })
}

/** v1.4 batch 3: what `/review` looks at — the uncommitted changes, or the branch against main / master. */
@Composable
fun ReviewScopeDialog(onPick: (Review.Scope) -> Unit, onDismiss: () -> Unit) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.review_pick_title)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple(Review.Scope.WORKING, R.string.review_scope_working, R.string.review_scope_working_desc),
                Triple(Review.Scope.BRANCH, R.string.review_scope_branch, R.string.review_scope_branch_desc)).forEach { (sc, t, d) ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(g.cardStrong).border(1.dp, g.stroke, RoundedCornerShape(14.dp))
                    .clickable { onPick(sc) }.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(stringResource(t), style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    Text(stringResource(d), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}
