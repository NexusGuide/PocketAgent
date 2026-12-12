package com.pocketagent.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.FileChange
import com.pocketagent.app.agent.LiveCmd
import com.pocketagent.app.data.AppJson
import com.pocketagent.app.data.MessageEntity
import com.pocketagent.app.ui.screens.LiveOutput
import com.pocketagent.app.ui.screens.ansiAnnotated
import com.pocketagent.app.ui.theme.CodeColors
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.util.*
import kotlinx.coroutines.delay

@Composable
fun uiLang(): UiLang = UiLang.of(LocalConfiguration.current.locales[0]?.language)

fun MessageEntity.fileChange(): FileChange? = changeJson?.let { runCatching { AppJson.decodeFromString(FileChange.serializer(), it) }.getOrNull() }

/** Maps a chat message to what the run reducer needs (diff counts are cached). */
fun MessageEntity.toRunMsg(): RunMsg {
    val ch = fileChange()?.let { c -> val (a, r) = DiffLines.counts(c); ChangeInfo(c.path, c.kind, c.oldText == null, a, r) }
    return RunMsg(id, role, content, toolName?.removePrefix("🤖 "), toolArgs, hasToolCalls = !toolCallsJson.isNullOrBlank(), isError = isError,
        change = ch, changeStatus = changeStatus, createdAt = createdAt)
}

/** Everything the run block needs from the agent for the live (last) run. */
class LiveRun(val running: Boolean, val status: String?, val streamText: String?, val command: LiveCmd?,
              /** v1.2 hotfix: time spent waiting for the user's approval (the timer does not count it) */
              val waitMs: Long = 0, val waitingSince: Long? = null)

/**
 * One agent run under its user message: a single live status line (tap → step panel), compact approval cards,
 * connection cards, the final answer, a "continue" card at the step limit and a changed-files summary.
 */
@Composable
fun RunBlock(
    key: Any, user: MessageEntity?, run: RunSummary, byId: Map<Long, MessageEntity>, live: LiveRun, detailsDefault: Boolean,
    onContinue: (() -> Unit)?, answer: @Composable (MessageEntity) -> Unit, onRetry: (() -> Unit)? = null,
    /** v1.4: the to-do progress card pinned at the top of the run that wrote the list */
    todoCard: (@Composable () -> Unit)? = null,
    /** v1.4 batch 2: the saved plan's card (relative path) under the plan answer */
    planCard: (@Composable (String) -> Unit)? = null,
    /** v1.4 batch 3: the findings card of a review run (session id) */
    reviewCard: (@Composable (String) -> Unit)? = null,
    /** v1.4 batch 3: the diff + push card after a resolve-PR-comments run */
    prPushCard: (@Composable (com.pocketagent.app.git.PrComments.Target) -> Unit)? = null,
) {
    val lang = uiLang()
    var expanded by rememberSaveable(key) { mutableStateOf(detailsDefault && live.running) }
    LaunchedEffect(detailsDefault) { if (detailsDefault && live.running) expanded = true }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        todoCard?.invoke()
        val plainStreaming = live.running && run.steps.isEmpty() && run.pending.isEmpty() && run.questions.isEmpty() && run.asked.isEmpty()
        if (run.hasActivity && !(plainStreaming && !live.streamText.isNullOrEmpty())) {
            RunStatusLine(run, live, lang, expanded) { expanded = !expanded }
            AnimatedVisibility(expanded) { RunPanel(user, run, byId, live, lang, detailsDefault) }
        }
        if (plainStreaming && !live.streamText.isNullOrEmpty()) MarkdownText(live.streamText)
        run.connections.forEach { m -> byId[m.id]?.let { ConnectionCard(it) } }
        run.asked.forEach { m -> byId[m.id]?.let { AskedLine(it) } }
        run.questions.forEach { m -> byId[m.id]?.let { AskUserCard(it) } }
        if (run.pending.isNotEmpty()) ApprovalCard(run.pending.mapNotNull { byId[it.id] })
        if (run.state == RunSummary.State.MAX_STEPS) MaxStepsCard(run.maxSteps ?: 0, onContinue)
        if (run.state == RunSummary.State.FAILED && com.pocketagent.app.util.NetFail.isNet(run.error)) NetFailCard(com.pocketagent.app.util.NetFail.raw(run.error!!), onRetry)
        else if (run.state == RunSummary.State.FAILED && run.error != null) Text("⚠ " + run.error, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.08f)).padding(horizontal = 12.dp, vertical = 8.dp))
        run.answerId?.let { id -> byId[id]?.let { answer(it) } }
        if (planCard != null && !live.running) run.plans.forEach { p -> planCard(p) }
        if (reviewCard != null && !live.running) run.reviews.forEach { r -> reviewCard(r) }
        if (prPushCard != null && !live.running) run.prPushes.lastOrNull()?.let { t -> prPushCard(t) }
        // v1.3.3: also while the run works, so automatic edits show up at once as collapsed file +N −M rows (tap → diff)
        if (run.changed.isNotEmpty()) ChangedFilesCard(run.changed, byId, collapsed = live.running)
        run.notes.forEach { n ->
            Text(n.content, style = MaterialTheme.typography.labelMedium, color = if (n.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp))
        }
    }
}

@Composable
private fun PulsingDot(color: Color) {
    val t = rememberInfiniteTransition(label = "dot")
    val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(3) { i -> Box(Modifier.size(5.dp).alpha(if (i == 1) a else 1.25f - a).clip(CircleShape).background(color)) }
    }
}

@Composable
private fun RunStatusLine(run: RunSummary, live: LiveRun, lang: UiLang, expanded: Boolean, onToggle: () -> Unit) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (live.running) LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val waited = live.waitMs + (live.waitingSince?.let { now - it } ?: 0L)
    val dur = StepLabels.elapsed((run.durationMs(now) - waited).coerceAtLeast(0), lang)
    val steps = StepLabels.steps(run.toolSteps, lang)
    val (text, color) = when (run.state) {
        RunSummary.State.RUNNING, RunSummary.State.AWAITING -> StepLabels.action(when {
            run.state != RunSummary.State.AWAITING -> live.status
            run.questions.isNotEmpty() && run.pending.isEmpty() -> "awaiting_answer"
            else -> "awaiting_approval" }, lang) to cs.onSurface
        RunSummary.State.DONE -> stringResource(R.string.run_done) + " · " + steps to cs.onSurfaceVariant
        RunSummary.State.STOPPED -> stringResource(R.string.run_stopped) + " · " + steps to cs.onSurfaceVariant
        RunSummary.State.FAILED -> stringResource(R.string.run_failed_short) + " · " + steps to cs.error
        RunSummary.State.MAX_STEPS -> stringResource(R.string.run_max_steps) + " · " + steps to cs.onSurfaceVariant
    }
    val rot by animateFloatAsState(if (expanded) 180f else 0f, label = "chev")
    Row(Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onToggle).padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
            when (run.state) {
                RunSummary.State.RUNNING, RunSummary.State.AWAITING -> PulsingDot(g.accent.primary)
                RunSummary.State.DONE -> Text("✓", color = CodeColors.addedText, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                RunSummary.State.FAILED -> Text("!", color = cs.error, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                else -> Text("⏸", color = cs.onSurfaceVariant, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(8.dp))
        Text(dur, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp).rotate(rot), tint = cs.onSurfaceVariant)
    }
}

@Composable
private fun RunPanel(user: MessageEntity?, run: RunSummary, byId: Map<Long, MessageEntity>, live: LiveRun, lang: UiLang, detailsDefault: Boolean) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    val title = remember(user?.id) { user?.content?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.let { if (it.length > 70) it.take(69) + "…" else it } }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.card).border(1.dp, g.stroke, RoundedCornerShape(16.dp)).padding(vertical = 6.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleSmall.forContent(title).copy(textDirection = TextDirection.Content), maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        val items = remember(run.steps) { StepGrouping.group(run.steps, minRun = 3, key = { it.id }) { it is RunSummary.ToolStep } }
        items.forEach { it0 ->
            when (it0) {
                is StepGrouping.Item.Single -> StepItem(it0.item, byId, lang)
                is StepGrouping.Item.Group -> StepGroupRow(it0.items, byId, lang, detailsDefault)
            }
        }
        if (live.running) {
            if (!live.streamText.isNullOrBlank() && run.steps.isNotEmpty()) Text(NotifTextPlain(live.streamText), style = MaterialTheme.typography.bodySmall.forContent(live.streamText)
                .copy(textDirection = TextDirection.Content), color = cs.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.6.dp)
                Spacer(Modifier.width(10.dp))
                Text(live.command?.let { StepLabels.tool("run_command", "{\"cmd\":" + kotlinx.serialization.json.JsonPrimitive(it.cmd) + "}", lang) } ?: StepLabels.action(live.status, lang),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            live.command?.runId?.let { LiveOutput(it, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), maxHeight = 180) }
        }
    }
}

private fun NotifTextPlain(s: String) = com.pocketagent.app.service.NotifText.summary(s, 400)

private fun stepIcon(tool: String?, change: Boolean): Int = when {
    change -> R.drawable.ic_line_edit
    tool == null -> R.drawable.ic_line_zap
    tool in CommandDisplay.TERMINAL_TOOLS -> R.drawable.ic_line_terminal
    tool == "read_file" -> R.drawable.ic_line_file_text
    tool == "list_dir" -> R.drawable.ic_line_folder
    tool == "search_code" || tool == "codebase_search" -> R.drawable.ic_line_search
    tool == "fetch_url" || tool == "http_request" -> R.drawable.ic_line_globe
    tool.startsWith("git") -> R.drawable.ic_line_code
    tool.contains("__") -> R.drawable.ic_line_plug
    tool.startsWith("memory") || tool == "load_skill" -> R.drawable.ic_line_bookmark
    tool == "request_connection" -> R.drawable.ic_line_key
    else -> R.drawable.ic_line_zap
}

@Composable
private fun StepItem(step: RunSummary.Step, byId: Map<Long, MessageEntity>, lang: UiLang) {
    when (step) {
        is RunSummary.Narration -> {
            var open by remember(step.id) { mutableStateOf(false) }
            val short = remember(step.text) { NotifTextPlain(step.text) }
            Box(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 4.dp)) {
                if (open) MarkdownText(step.text)
                else Text(short, style = MaterialTheme.typography.bodySmall.forContent(short).copy(textDirection = TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        is RunSummary.ToolStep -> StepRow(step, byId[step.id], lang)
    }
}

@Composable
fun StepRow(step: RunSummary.ToolStep, m: MessageEntity?, lang: UiLang) {
    var open by remember(step.id) { mutableStateOf(false) }
    val msg = step.msg
    val label = remember(msg.id, lang, step.ok, step.running) {
        msg.change?.let { StepLabels.change(it.kind, it.path, it.isNew, lang) } ?: StepLabels.tool(msg.toolName, msg.toolArgs, lang, done = step.ok && !step.running)
    }
    val cs = MaterialTheme.colorScheme
    val rot by animateFloatAsState(if (open) 90f else 0f, label = "chev")
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(stepIcon(msg.toolName, msg.change != null)), null, Modifier.size(15.dp), tint = if (step.ok) cs.onSurfaceVariant else cs.error)
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.bodySmall.forContent(label), color = if (step.ok) cs.onSurface else cs.error, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            msg.change?.let { c ->
                Spacer(Modifier.width(6.dp))
                Ltr { Text("+${c.added} −${c.removed}", fontSize = 11.sp, color = cs.onSurfaceVariant, fontFamily = FontFamily.Monospace) }
            }
            if (!step.ok) { Spacer(Modifier.width(6.dp)); Text("✗", color = cs.error, fontSize = 12.sp) }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp).rotate(rot), tint = cs.onSurfaceVariant.copy(alpha = 0.7f))
        }
        AnimatedVisibility(open) { if (m != null) Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) { StepDetails(m) } }
    }
}

@Composable
private fun StepGroupRow(items: List<RunSummary.Step>, byId: Map<Long, MessageEntity>, lang: UiLang, detailsDefault: Boolean) {
    var open by remember(items.first().id) { mutableStateOf(detailsDefault) }
    val cs = MaterialTheme.colorScheme
    val failed = items.count { (it as? RunSummary.ToolStep)?.ok == false }
    Column {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_line_tasks), null, Modifier.size(15.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Text(StepLabels.steps(items.size, lang) + if (failed > 0) " · ✗ " + (if (lang == UiLang.FA) Bidi.persianDigits(failed.toString()) else failed.toString()) else "",
                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp).rotate(if (open) 180f else 0f), tint = cs.onSurfaceVariant)
        }
        AnimatedVisibility(open) { Column(Modifier.padding(start = 10.dp)) { items.forEach { StepItem(it, byId, lang) } } }
    }
}

/** Details of one step: terminal card, file card, diff or the raw result. */
@Composable
fun StepDetails(m: MessageEntity) {
    val tool = m.toolName?.removePrefix("🤖 ")
    val change = remember(m.changeJson) { m.fileChange() }
    when {
        change != null -> DiffCard(change, m.changeStatus, {}, {}, previewLines = 12, flat = false)
        tool in CommandDisplay.TERMINAL_TOOLS -> {
            TerminalCard(CommandDisplay.fromToolArgs(tool, m.toolArgs) ?: tool ?: "", TerminalResult.parse(m.content, m.isError))
        }
        tool == "read_file" -> FileCard(m)
        tool == "spawn_subagent" -> MarkdownText(m.content)
        else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val args = remember(m.toolArgs) { CommandDisplay.argsSummary(m.toolArgs, 300) }
            if (args.isNotBlank()) Ltr { Text(args, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            CodeBlock(m.content, maxChars = 6000)
        }
    }
}

/** Compact file card for read_file: path, line range / count, the content (sideways scroll, capped). */
@Composable
private fun FileCard(m: MessageEntity) {
    val f = remember(m.id) { FileStep.from(m.toolName, m.toolArgs, m.content) } ?: return
    Ltr {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CodeColors.codeBg)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_line_file_code), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(f.path, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(listOfNotNull(f.range?.let { "L$it" }, f.lines?.let { "$it lines" }).joinToString(" · "), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) { CodeBlock(m.content, maxChars = 8000, bare = true) }
        }
    }
}

/** Terminal card: `$ command`, status (running / ✓ / ✗ exit N), run time and colored (ANSI) output. */
@Composable
fun TerminalCard(cmd: String, r: TerminalResult?, runId: String? = null) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    var all by remember(cmd, r) { mutableStateOf(false) }
    Ltr {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CodeColors.codeBg).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text("$", color = g.accent.secondary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    r == null -> { CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.5.dp); Text(stringResource(R.string.running), fontSize = 11.sp, color = cs.onSurfaceVariant) }
                    r.declined -> StatusChip(stringResource(R.string.term_declined), cs.onSurfaceVariant)
                    r.ok -> StatusChip("✓ exit " + (r.exitCode ?: 0), CodeColors.addedText)
                    else -> StatusChip("✗ " + (r.exitCode?.let { "exit $it" } ?: stringResource(R.string.run_failed)), CodeColors.removedText)
                }
                r?.durationMs?.let { Text("⏱ " + TerminalResult.formatDuration(it), fontSize = 11.sp, color = cs.onSurfaceVariant) }
            }
            if (r?.error != null) Text(r.error, fontSize = 11.sp, color = CodeColors.removedText, fontFamily = FontFamily.Monospace)
            if (runId != null && r == null) LiveOutput(runId, maxHeight = 200)
            val out = r?.output.orEmpty()
            if (out.isNotBlank()) {
                val lines = remember(out) { out.lines() }
                val shown = if (all || lines.size <= 14) out else lines.takeLast(14).joinToString("\n")
                SelectionContainer {
                    Text(ansiAnnotated(shown, g.dark), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState()))
                }
                if (lines.size > 14) TextButton(onClick = { all = !all }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp), modifier = Modifier.heightIn(min = 26.dp)) {
                    Text(if (all) stringResource(R.string.show_less) else stringResource(R.string.show_more_n, lines.size - 14), fontSize = 11.sp)
                }
            }
        }
    }
}

/** One compact card for file changes that wait for approval; "accept all" when several are pending. */
@Composable
fun ApprovalCard(pending: List<MessageEntity>) {
    if (pending.isEmpty()) return
    val app = PocketAgentApp.instance
    var preview by remember { mutableStateOf<MessageEntity?>(null) }
    val cs = MaterialTheme.colorScheme
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.approval_needed), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (pending.size > 1) PillButton(stringResource(R.string.accept_all), { pending.forEach { app.agent.decideChange(it.id, true) } }, style = PillStyle.PRIMARY, small = true)
            }
            pending.forEach { m ->
                val c = remember(m.changeJson) { m.fileChange() } ?: return@forEach
                val (a, r) = remember(c) { DiffLines.counts(c) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(changeKindLabel(c), style = MaterialTheme.typography.labelSmall, color = cs.primary,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(cs.primary.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 1.dp))
                    Spacer(Modifier.width(6.dp))
                    Ltr { Text(c.path, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
                    Spacer(Modifier.weight(1f))
                    Ltr { Text("+$a −$r", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant) }
                }
                // v1.2 hotfix: the agent's plain-language reason for this change
                val why = remember(m.toolArgs) { com.pocketagent.app.util.ToolArgs.explanation(m.toolArgs) }
                if (why != null) Text(why, style = MaterialTheme.typography.bodySmall.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PillButton(stringResource(R.string.preview), { preview = m }, small = true)
                    PillButton("✓ " + stringResource(R.string.accept), { app.agent.decideChange(m.id, true) }, style = PillStyle.PRIMARY, small = true)
                    PillButton(stringResource(R.string.reject), { app.agent.decideChange(m.id, false) }, small = true)
                }
            }
            // v1.3.3: allow this kind of change (edit / delete) always or for this chat, and accept what is waiting
            val kinds = remember(pending) { pending.mapNotNull { it.fileChange()?.let { c -> com.pocketagent.app.util.PermPolicy.forChange(c.kind) } }.toSet() }
            val chatId = pending.first().chatId
            if (kinds.isNotEmpty()) {
                Text(stringResource(R.string.perm_asking_because, kinds.sortedBy { it.ordinal }.map { com.pocketagent.app.ui.screens.permKindLabel(it) }.joinToString("، ")),
                    style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = { app.agent.acceptChangesAllowing(kinds, chatId, pending.map { it.id }, always = true) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(stringResource(R.string.perm_always_kind), fontSize = 12.sp)
                    }
                    TextButton(onClick = { app.agent.acceptChangesAllowing(kinds, chatId, pending.map { it.id }, always = false) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(stringResource(R.string.perm_allow_chat), fontSize = 12.sp)
                    }
                }
            }
        }
    }
    preview?.let { m -> DiffDialog(listOf(m)) { preview = null } }
}

/** Summary of the run's changed files; tap a file to see its diff(s). */
@Composable
fun ChangedFilesCard(files: List<RunSummary.FileTotal>, byId: Map<Long, MessageEntity>, collapsed: Boolean = false) {
    var open by remember { mutableStateOf<RunSummary.FileTotal?>(null) }
    var expanded by remember { mutableStateOf(!collapsed) }
    LaunchedEffect(collapsed) { if (!collapsed) expanded = true }
    val cs = MaterialTheme.colorScheme
    val lang = uiLang()
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(vertical = 6.dp)) {
            val added = files.sumOf { it.added }; val removed = files.sumOf { it.removed }
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.changed_files) + " · " + (if (lang == UiLang.FA) Bidi.persianDigits(files.size.toString()) else files.size.toString()),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (!expanded) Ltr { Row { Text("+$added", fontSize = 11.sp, color = CodeColors.addedText, fontFamily = FontFamily.Monospace); Text(" −$removed", fontSize = 11.sp, color = CodeColors.removedText, fontFamily = FontFamily.Monospace) } }
                Text(if (expanded) " ▾" else " ▸", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            }
            if (expanded) files.forEach { f ->
                Row(Modifier.fillMaxWidth().clickable { open = f }.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(if (f.kind == "delete") R.drawable.ic_line_trash else R.drawable.ic_line_file_code), null, Modifier.size(15.dp), tint = cs.primary)
                    Spacer(Modifier.width(10.dp))
                    Ltr { Text(f.path, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)) }
                    if (f.isNew) { StatusChip(stringResource(R.string.diff_new), cs.primary); Spacer(Modifier.width(6.dp)) }
                    Ltr { Row { Text("+${f.added}", fontSize = 11.sp, color = CodeColors.addedText, fontFamily = FontFamily.Monospace); Text(" −${f.removed}", fontSize = 11.sp, color = CodeColors.removedText, fontFamily = FontFamily.Monospace) } }
                }
            }
        }
    }
    open?.let { f -> DiffDialog(f.ids.mapNotNull { byId[it] }) { open = null } }
}

@Composable
fun DiffDialog(msgs: List<MessageEntity>, onDismiss: () -> Unit) {
    val app = PocketAgentApp.instance
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.85f)) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    msgs.forEach { m ->
                        val c = remember(m.changeJson) { m.fileChange() } ?: return@forEach
                        DiffCard(c, m.changeStatus, onAccept = { app.agent.decideChange(m.id, true); onDismiss() }, onReject = { app.agent.decideChange(m.id, false); onDismiss() },
                            previewLines = 600, startExpanded = true, flat = true)
                    }
                }
            }
        }
    }
}

/** v1.2: friendly "Connection lost" card with Retry (resumes from the failed step); the raw error is behind "Details". */
@Composable
private fun NetFailCard(raw: String, onRetry: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.net_failed_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.net_failed_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onRetry != null) { Spacer(Modifier.width(8.dp)); PillButton(stringResource(R.string.net_retry), onRetry, style = PillStyle.PRIMARY, small = true) }
            }
            Text((if (open) "▾ " else "▸ ") + stringResource(R.string.net_details), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(2.dp))
            AnimatedVisibility(open) { Text(raw, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun MaxStepsCard(max: Int, onContinue: (() -> Unit)?) {
    val lang = uiLang()
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.run_max_steps), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.run_max_steps_body, if (lang == UiLang.FA) Bidi.persianDigits(max.toString()) else max.toString()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onContinue != null) { Spacer(Modifier.width(8.dp)); PillButton(stringResource(R.string.continue_run), onContinue, style = PillStyle.PRIMARY, small = true) }
        }
    }
}
