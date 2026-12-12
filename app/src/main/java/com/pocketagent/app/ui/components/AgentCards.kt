package com.pocketagent.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.AskUser
import com.pocketagent.app.agent.AskUserAnswer
import com.pocketagent.app.agent.SteerQueue
import com.pocketagent.app.agent.TodoItem
import com.pocketagent.app.agent.Todos
import com.pocketagent.app.data.MessageEntity
import com.pocketagent.app.ui.theme.CodeColors
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.util.Bidi
import com.pocketagent.app.util.UiLang
import kotlinx.coroutines.launch

private fun num(n: Int, lang: UiLang) = if (lang == UiLang.FA) Bidi.persianDigits(n.toString()) else n.toString()

/**
 * v1.4: the agent's to-do list as ONE compact line pinned at the top of the run that wrote it — a thin progress ring,
 * "۳ از ۷ انجام شد" and the current item; tap to expand the checklist (expand state kept per chat). Quiet by design:
 * no row per update in the step list.
 */
@Composable
fun TodoProgressCard(chatId: Long, items: List<TodoItem>, live: Boolean) {
    if (items.isEmpty()) return
    val lang = uiLang()
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    var expanded by rememberSaveable("todos-$chatId") { mutableStateOf(false) }
    val done = Todos.doneCount(items)
    val current = Todos.current(items)
    val allDone = Todos.allDone(items)
    val progress by animateFloatAsState(done.toFloat() / items.size, label = "todo-progress")
    val rot by animateFloatAsState(if (expanded) 180f else 0f, label = "todo-chev")
    val desc = stringResource(if (expanded) R.string.todo_collapse else R.string.todo_expand)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.card).border(1.dp, g.stroke, RoundedCornerShape(16.dp)).animateContentSize()) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.semantics { contentDescription = desc }.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { 1f }, modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp, color = g.stroke, trackColor = Color.Transparent)
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp,
                    color = if (allDone) CodeColors.addedText else g.accent.primary, trackColor = Color.Transparent)
                if (allDone) Text("✓", fontSize = 10.sp, color = CodeColors.addedText)
            }
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.todo_progress, num(done, lang), num(items.size, lang)), style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1)
            if (!expanded && current != null) {
                Text("  ·  ", style = MaterialTheme.typography.labelMedium, color = cs.outline)
                Text(current.text, style = MaterialTheme.typography.bodySmall.forContent(current.text), color = cs.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
            Spacer(Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp).rotate(rot), tint = cs.onSurfaceVariant)
        }
        // thin linear bar under the line (only while collapsed)
        if (!expanded) Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(2.dp).clip(CircleShape).background(g.stroke)) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(CircleShape).background(if (allDone) CodeColors.addedText else g.accent.primary))
        }
        if (!expanded) Spacer(Modifier.height(8.dp))
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items.forEach { t -> TodoRow(t, live) }
            }
        }
    }
}

@Composable
private fun TodoRow(t: TodoItem, live: Boolean) {
    val cs = MaterialTheme.colorScheme
    val g = LocalGlass.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 2.dp).size(16.dp), contentAlignment = Alignment.Center) {
            when (t.status) {
                TodoItem.DONE -> Box(Modifier.size(16.dp).clip(CircleShape).background(CodeColors.addedText.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_line_check), null, Modifier.size(11.dp), tint = CodeColors.addedText)
                }
                TodoItem.IN_PROGRESS -> if (live) CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp, color = g.accent.primary)
                    else Box(Modifier.size(10.dp).clip(CircleShape).background(g.accent.primary))
                else -> Box(Modifier.size(13.dp).clip(CircleShape).border(1.4.dp, cs.outline, CircleShape))
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(t.text, style = MaterialTheme.typography.bodySmall.forContent(t.text).copy(textDirection = TextDirection.Content,
                textDecoration = if (t.isDone) TextDecoration.LineThrough else null),
            color = when { t.isDone -> cs.onSurfaceVariant.copy(alpha = 0.7f); t.isActive -> cs.onSurface; else -> cs.onSurfaceVariant })
    }
}

/**
 * v1.4 ask_user: the question with one-tap choice chips (single choice answers at once; multi-select and typed answers
 * use the Send pill). The run waits until the user answers; the card then collapses into [AskedLine].
 */
@Composable
fun AskUserCard(m: MessageEntity) {
    val req = remember(m.toolArgs) { AskUser.parse(m.toolArgs).first } ?: return
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    var picked by remember(m.id) { mutableStateOf(setOf<String>()) }
    var text by remember(m.id) { mutableStateOf("") }
    var busy by remember(m.id) { mutableStateOf(false) }
    var failed by remember(m.id) { mutableStateOf(false) }
    fun submit(a: AskUserAnswer) {
        if (busy) return
        busy = true
        scope.launch { val ok = app.agent.answerQuestion(m.id, a); busy = false; failed = !ok }
    }
    GlassCard(Modifier.fillMaxWidth(), radius = 18.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).background(g.accent.primary.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Text("?", color = g.accent.primary, fontSize = 13.sp, style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ask_title), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            }
            Text(req.question, style = MaterialTheme.typography.titleMedium.forContent(req.question).copy(textDirection = TextDirection.Content))
            if (req.multiSelect) Text(stringResource(R.string.ask_multi_hint), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            FlowRowCompat(spacing = 8.dp) {
                req.options.forEach { o ->
                    val on = o in picked
                    Row(Modifier.clip(CircleShape).background(if (on) g.accent.primary.copy(alpha = 0.22f) else g.cardStrong)
                        .border(1.dp, if (on) g.accent.primary else g.stroke, CircleShape)
                        .clickable(enabled = !busy) { if (req.multiSelect) picked = if (on) picked - o else picked + o else submit(AskUserAnswer(listOf(o))) }
                        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (on) { Icon(painterResource(R.drawable.ic_line_check), null, Modifier.size(13.dp), tint = g.accent.primary); Spacer(Modifier.width(6.dp)) }
                        Text(o, style = MaterialTheme.typography.labelLarge.forContent(o), color = if (on) g.accent.primary else cs.onSurface)
                    }
                }
            }
            if (req.allowFreeText) Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(g.cardStrong).border(1.dp, g.stroke, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)) {
                if (text.isEmpty()) Text(stringResource(R.string.ask_free_hint), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                BasicTextField(text, { text = it.take(AskUser.MAX_TEXT) }, enabled = !busy,
                    textStyle = MaterialTheme.typography.bodyMedium.forContent(text).copy(color = cs.onSurface, textDirection = TextDirection.Content),
                    cursorBrush = SolidColor(cs.primary), modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp))
            }
            if (failed) Text(stringResource(R.string.ask_invalid), style = MaterialTheme.typography.labelMedium, color = cs.error)
            if (req.multiSelect || (req.allowFreeText && text.isNotBlank())) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PillButton(stringResource(R.string.ask_send), { submit(AskUserAnswer(req.options.filter { it in picked }, text.trim().ifEmpty { null })) },
                    style = PillStyle.PRIMARY, small = true, enabled = !busy && (picked.isNotEmpty() || text.isNotBlank()))
            }
        }
    }
}

/** A question of this run that is over: "❓ question → your answer" (or expired / cancelled), one quiet line. */
@Composable
fun AskedLine(m: MessageEntity) {
    val req = remember(m.toolArgs) { AskUser.parse(m.toolArgs).first }
    val ans = remember(m.content) { AskUser.answerOf(m.content) }
    val cs = MaterialTheme.colorScheme
    val tail = when {
        ans != null -> stringResource(R.string.ask_answered, (ans.selected + listOfNotNull(ans.text)).joinToString(" · "))
        m.changeStatus == AskUser.EXPIRED -> stringResource(R.string.ask_expired)
        m.changeStatus == AskUser.CANCELLED -> stringResource(R.string.ask_cancelled)
        else -> m.content.lineSequence().firstOrNull().orEmpty()
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        req?.question?.let { q -> Text("❓ " + q, style = MaterialTheme.typography.bodySmall.forContent(q).copy(textDirection = TextDirection.Content),
            color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        Text(tail, style = MaterialTheme.typography.labelMedium.forContent(tail).copy(textDirection = TextDirection.Content),
            color = if (ans != null) cs.onSurface else cs.outline, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 18.dp, top = 1.dp))
    }
}

/**
 * v1.4 steering: a message sent while the agent works — a small faded bubble at the end of the chat with
 * "در صف — بعد از قدم فعلی می‌رسه" and × (puts the text back into the composer).
 */
@Composable
fun QueuedBubble(item: SteerQueue.Item, onRemove: () -> Unit) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Row(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp))
            .background(g.accent.primary.copy(alpha = if (g.dark) 0.14f else 0.09f))
            .border(1.dp, g.stroke, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp))
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(item.text, style = MaterialTheme.typography.bodyMedium.forContent(item.text).copy(textDirection = TextDirection.Content),
                color = cs.onSurface.copy(alpha = 0.75f), maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Box(Modifier.size(28.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_line_close), stringResource(R.string.queued_remove), Modifier.size(13.dp), tint = cs.onSurfaceVariant)
            }
        }
        Row(Modifier.padding(top = 3.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🕓 " + stringResource(R.string.queued_label), style = MaterialTheme.typography.labelSmall, color = cs.outline)
        }
    }
}

/** Minimal wrapping row (FlowRow is still experimental in this Compose version): places children left→right, wraps. */
@Composable
fun FlowRowCompat(modifier: Modifier = Modifier, spacing: androidx.compose.ui.unit.Dp = 8.dp, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val maxW = constraints.maxWidth
        val rows = ArrayList<MutableList<androidx.compose.ui.layout.Placeable>>()
        var cur = ArrayList<androidx.compose.ui.layout.Placeable>(); var w = 0
        placeables.forEach { p ->
            if (cur.isNotEmpty() && w + gap + p.width > maxW) { rows += cur; cur = ArrayList(); w = 0 }
            w += (if (cur.isEmpty()) 0 else gap) + p.width; cur += p
        }
        if (cur.isNotEmpty()) rows += cur
        val height = rows.sumOf { r -> r.maxOf { it.height } } + gap * (rows.size - 1).coerceAtLeast(0)
        layout(if (constraints.hasBoundedWidth) maxW else rows.maxOfOrNull { r -> r.sumOf { it.width } + gap * (r.size - 1) } ?: 0, height.coerceAtLeast(0)) {
            var y = 0
            rows.forEach { r ->
                var x = 0
                r.forEach { p -> p.placeRelative(x, y); x += p.width + gap }
                y += r.maxOf { it.height } + gap
            }
        }
    }
}

/**
 * v1.4 batch 2: the plan a Plan-mode run saved (.pocketagent/plans/…) — one compact card under the plan answer: file name,
 * «ویرایش» (opens the editor) and the primary «ساختش کن / Build plan» (Agent mode, plan pinned, to-dos seeded).
 * Once built it says the plan is pinned for the agent, with «برداشتن» to unpin.
 */
@Composable
fun PlanCard(path: String, pinned: Boolean, canBuild: Boolean, onBuild: () -> Unit, onEdit: () -> Unit, onUnpin: () -> Unit) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.card).border(1.dp, g.stroke, RoundedCornerShape(16.dp))
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(g.accent.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_line_plan), null, Modifier.size(16.dp), tint = g.accent.primary)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (pinned) R.string.plan_card_pinned else R.string.plan_card_saved), style = MaterialTheme.typography.labelLarge, color = cs.onSurface, maxLines = 1)
                Ltr { Text(path.substringAfterLast('/'), style = MaterialTheme.typography.labelSmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(stringResource(R.string.plan_edit), onEdit, style = PillStyle.GHOST, small = true)
            if (pinned) PillButton(stringResource(R.string.plan_unpin), onUnpin, style = PillStyle.GHOST, small = true)
            else PillButton(stringResource(R.string.plan_build), onBuild, style = PillStyle.PRIMARY, small = true, enabled = canBuild)
        }
    }
}

/** v1.4 batch 2: the slash-command popup above the composer (name + one-line description + kind). */
@Composable
fun SlashPopup(items: List<com.pocketagent.app.agent.SlashCommands.Command>, onPick: (com.pocketagent.app.agent.SlashCommands.Command) -> Unit, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(14.dp)).background(g.cardStrong).border(1.dp, g.stroke, RoundedCornerShape(14.dp))
        .verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        items.forEach { c ->
            Row(Modifier.fillMaxWidth().clickable { onPick(c) }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Ltr { Text("/" + c.name, style = MaterialTheme.typography.bodyMedium, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = cs.onSurface, maxLines = 1) }
                Spacer(Modifier.width(10.dp))
                Text(c.description, style = MaterialTheme.typography.bodySmall.forContent(c.description), color = cs.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(when (c.kind) {
                    com.pocketagent.app.agent.SlashCommands.Kind.BUILTIN -> R.string.slash_kind_builtin
                    com.pocketagent.app.agent.SlashCommands.Kind.SKILL -> R.string.slash_kind_skill
                    com.pocketagent.app.agent.SlashCommands.Kind.CUSTOM -> R.string.slash_kind_custom
                }), style = MaterialTheme.typography.labelSmall, color = cs.outline, maxLines = 1)
            }
        }
    }
}
