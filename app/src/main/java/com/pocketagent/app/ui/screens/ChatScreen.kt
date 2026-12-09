package com.pocketagent.app.ui.screens

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import com.pocketagent.app.agent.AgentManager
import com.pocketagent.app.ui.theme.LocalGlass
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.FileChange
import com.pocketagent.app.data.AppJson
import com.pocketagent.app.data.Attachment
import com.pocketagent.app.data.MessageEntity
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.util.Mentions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

fun fmtTokens(n: Long): String = when {
    n >= 1_000_000 -> String.format("%.1fM", n / 1_000_000.0)
    n >= 1000 -> String.format("%.1fk", n / 1000.0)
    else -> n.toString()
}

private val attListSer = ListSerializer(Attachment.serializer())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(nav: NavController, chatId: Long) {
    val app = PocketAgentApp.instance
    val dao = app.db.chatDao()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val chat by dao.chatFlow(chatId).collectAsStateWithLifecycle(null)
    val messages by dao.messagesFlow(chatId).collectAsStateWithLifecycle(emptyList())
    val running by app.agent.running.collectAsStateWithLifecycle()
    val streamingMap by app.agent.streaming.collectAsStateWithLifecycle()
    val statusMap by app.agent.status.collectAsStateWithLifecycle()
    val subMap by app.agent.subagents.collectAsStateWithLifecycle()
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    val selections by app.agent.pendingSelection.collectAsStateWithLifecycle()
    val isRunning = chatId in running
    val streamText = streamingMap[chatId]
    val agentStatus = statusMap[chatId]
    val subs = subMap[chatId].orEmpty()
    var input by remember { mutableStateOf(TextFieldValue("")) }
    var attachments by remember { mutableStateOf(listOf<Attachment>()) }
    var showModelPicker by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var applyReq by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var restoreMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var attachMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val c = chat
    val project = c?.projectName
    val selection = project?.let { selections[it] }

    var projectFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var projectDirs by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(project) {
        if (project != null && !AgentManager.isGeneral(project)) withContext(Dispatchers.IO) { projectFiles = app.projects.listFiles(project); projectDirs = app.projects.listDirs(project) }
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { try { attachments = attachments + app.agent.importAttachment(uri) } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() } }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch { try { attachments = attachments + app.agent.importAttachment(uri) } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() } }
    }

    val visible = remember(messages) { messages.filter { !(it.role == "assistant" && it.content.isBlank()) } }
    LaunchedEffect(visible.size, streamText?.length, agentStatus, subs.size) {
        val total = visible.size + (if (isRunning) 1 else 0)
        if (total > 0) { if (streamText != null) listState.scrollToItem(total - 1) else listState.animateScrollToItem(total - 1) }
    }
    val provider = providers.firstOrNull { it.id == c?.providerId }

    val general = project?.let { AgentManager.isGeneral(it) } == true
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val generalChats by dao.chatsFor(AgentManager.GENERAL).collectAsStateWithLifecycle(emptyList())
    ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = general, drawerContent = {
        ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surface, drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)) {
            Text(stringResource(R.string.conversations), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(20.dp))
            PillButton(stringResource(R.string.new_chat), {
                scope.launch { drawer.close(); val id = newGeneralChat(); nav.navigate(com.pocketagent.app.ui.Routes.chat(id)) { popUpTo("chat/{id}") { inclusive = true } } }
            }, style = PillStyle.PRIMARY, icon = Icons.Default.Add, modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(10.dp))
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(generalChats, key = { it.id }) { gc ->
                    NavigationDrawerItem(label = { Text(gc.title.ifBlank { stringResource(R.string.new_chat) }, maxLines = 1, overflow = TextOverflow.Ellipsis) }, selected = gc.id == chatId,
                        onClick = { scope.launch { drawer.close() }; if (gc.id != chatId) nav.navigate(com.pocketagent.app.ui.Routes.chat(gc.id)) { popUpTo("chat/{id}") { inclusive = true } } },
                        shape = RoundedCornerShape(16.dp))
                }
            }
        }
    }) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), { nav.popBackStack() }, size = 42.dp)
                if (general) { Spacer(Modifier.width(8.dp)); GlassIconButton(Icons.Default.Menu, stringResource(R.string.conversations), { scope.launch { drawer.open() } }, size = 42.dp) }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(c?.title?.ifBlank { null } ?: stringResource(R.string.new_chat), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (c != null) Ltr {
                        Text((if (general) "" else c.projectName + " · ") + "↑${fmtTokens(c.inputTokens)}  ↓${fmtTokens(c.outputTokens)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.rename_chat)) }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.compact_now)) }, enabled = !isRunning, onClick = { menu = false; app.agent.compactNow(chatId) })
                        if (!general) DropdownMenuItem(text = { Text(stringResource(R.string.open_files)) }, onClick = { menu = false; c?.let { nav.navigate(com.pocketagent.app.ui.Routes.project(it.projectName)) } })
                    }
                }
            }
            if (providers.isEmpty()) {
                Card(Modifier.padding(8.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.no_provider_msg), modifier = Modifier.weight(1f))
                        TextButton(onClick = { nav.navigate("providers") }) { Text(stringResource(R.string.add_provider)) }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (visible.isEmpty() && !isRunning) item { if (general) EmptyState("✦", stringResource(R.string.empty_general_title), stringResource(R.string.empty_general_body)) else EmptyChatHint(c?.mode ?: "agent") }
                items(visible, key = { it.id }) { m ->
                    MessageItem(m, isRunning, onApply = if (general) null else { code, path -> applyReq = code to path }, onRestore = { restoreMsg = m })
                }
                if (isRunning) item(key = "streaming") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (subs.isNotEmpty()) SubagentsCard(subs)
                        if (!streamText.isNullOrEmpty()) MarkdownText(streamText)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(statusLabel(agentStatus), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            // context chips
            if (attachments.isNotEmpty() || selection != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (selection != null) InputChip(selected = true, onClick = { app.agent.pendingSelection.value = app.agent.pendingSelection.value - project!! },
                    label = { Text("✂ " + selection.lineSequence().first().take(40), fontSize = 12.sp) }, trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(14.dp)) })
                attachments.forEach { a ->
                    InputChip(selected = false, onClick = { attachments = attachments - a },
                        label = { Text((if (a.mime.startsWith("image/")) "🖼 " else "📄 ") + a.name.take(24), fontSize = 12.sp) }, trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(14.dp)) })
                }
            }
            // @-mention suggestions
            val token = Mentions.activeToken(input.text, input.selection.start)
            val suggestions = remember(token, projectFiles, projectDirs) { mentionSuggestions(token, projectFiles, projectDirs) }
            if (!general && token != null && suggestions.isNotEmpty()) Surface(tonalElevation = 3.dp, shape = RoundedCornerShape(10.dp), modifier = Modifier.padding(horizontal = 8.dp).fillMaxWidth().heightIn(max = 220.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    suggestions.forEach { (label, insert) ->
                        Ltr {
                            Text(label, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    val cur = input.selection.start
                                    val start = cur - token.length
                                    val t = input.text.substring(0, start) + insert + input.text.substring(cur)
                                    input = TextFieldValue(t, TextRange(start + insert.length))
                                }.padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                    }
                }
            }
            Composer(
                input = input, onInput = { input = it }, general = general, isRunning = isRunning, canSend = input.text.isNotBlank() && providers.isNotEmpty(),
                providerLabel = provider?.name ?: stringResource(R.string.no_provider), providerBrand = brandIcon(provider?.type), model = c?.model ?: "",
                mode = c?.mode ?: "agent", onModel = { showModelPicker = true },
                onMode = { m -> c?.let { scope.launch { dao.updateChat(it.copy(mode = m)) } } },
                onAttachImage = { pickImage.launch("image/*") }, onAttachFile = { pickFile.launch("*/*") },
                onMention = { val t = input.text + (if (input.text.isEmpty() || input.text.endsWith(" ")) "@" else " @"); input = TextFieldValue(t, TextRange(t.length)) },
                onStop = { app.agent.stop(chatId) },
                onSend = {
                    val t = input.text.trim()
                    if (t.isNotEmpty()) { app.agent.send(chatId, t, attachments, selection); input = TextFieldValue(""); attachments = emptyList() }
                },
            )
        }
    }

    if (showModelPicker && c != null) ModelPickerDialog(c.providerId, c.model ?: "", onDismiss = { showModelPicker = false }) { pid, model ->
        showModelPicker = false
        scope.launch { dao.updateChat(c.copy(providerId = pid, model = model)) }
    }
    if (renaming && c != null) TextInputDialog(stringResource(R.string.rename_chat), stringResource(R.string.name), c.title, stringResource(R.string.save),
        onConfirm = { t -> renaming = false; scope.launch { dao.rename(chatId, t) } }, onDismiss = { renaming = false })
    restoreMsg?.let { m ->
        ConfirmDialog(stringResource(R.string.restore_checkpoint), stringResource(R.string.restore_checkpoint_msg), stringResource(R.string.restore), onConfirm = {
            restoreMsg = null
            scope.launch {
                try { val n = app.agent.restoreCheckpoint(m.id); Toast.makeText(context, context.getString(R.string.restored_n, n), Toast.LENGTH_SHORT).show() }
                catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
            }
        }, onDismiss = { restoreMsg = null })
    }
    applyReq?.let { (code, path) ->
        if (c != null) ApplyCodeDialog(c.projectName, c.providerId, c.model, code, path) { applyReq = null }
    }
}

/** Suggestions for an @-token: kinds, then fuzzy file/folder matches. Returns (label, text to insert). */
fun mentionSuggestions(token: String?, files: List<String>, dirs: List<String>): List<Pair<String, String>> {
    if (token == null || !token.startsWith("@")) return emptyList()
    val t = token.drop(1)
    fun fuzzy(q: String, list: List<String>) = list.mapNotNull { p -> Mentions.fuzzyScore(q, p)?.let { p to it } }.sortedByDescending { it.second }.take(30).map { it.first }
    return when {
        t.startsWith("file:") -> fuzzy(t.removePrefix("file:"), files).map { "📄 $it" to "@file:$it " }
        t.startsWith("folder:") -> fuzzy(t.removePrefix("folder:"), dirs).map { "📁 $it/" to "@folder:$it " }
        t.startsWith("web:") || t.startsWith("docs:") -> emptyList()
        else -> {
            val kinds = listOf("file:" to "📄 @file:", "folder:" to "📁 @folder:", "codebase" to "🔎 @codebase", "git" to "± @git (diff)",
                "web:" to "🌐 @web:https://…", "docs:" to "📚 @docs:https://…", "selection" to "✂ @selection")
                .filter { it.first.startsWith(t, ignoreCase = true) || t.isEmpty() }
                .map { (k, label) -> label to ("@" + k + if (k.endsWith(":")) "" else " ") }
            kinds + if (t.isNotEmpty()) fuzzy(t, files).take(12).map { "📄 $it" to "@file:$it " } else emptyList()
        }
    }
}

@Composable
private fun SubagentsCard(subs: List<com.pocketagent.app.agent.SubProgress>) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("🤖 " + stringResource(R.string.subagents), style = MaterialTheme.typography.labelLarge)
            subs.forEach { s ->
                val icon = when (s.state) { "done" -> "✓"; "error" -> "⚠"; "queued" -> "…"; else -> "●" }
                Text("$icon [${s.mode}] ${s.task.take(80)}  · ${s.steps} · ${s.status}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun statusLabel(s: String?): String = when (s) {
    null, "thinking" -> stringResource(R.string.status_thinking)
    "awaiting_approval" -> stringResource(R.string.status_awaiting)
    "compacting" -> stringResource(R.string.status_compacting)
    "context" -> stringResource(R.string.status_context)
    "checkpoint" -> stringResource(R.string.status_checkpoint)
    "subagents" -> stringResource(R.string.status_subagents)
    else -> stringResource(R.string.status_tool, s)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSelector(mode: String, enabled: Boolean, onChange: (String) -> Unit) {
    val modes = listOf("ask", "plan", "agent")
    SingleChoiceSegmentedButtonRow {
        modes.forEachIndexed { i, m ->
            SegmentedButton(selected = mode == m, onClick = { onChange(m) }, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(i, modes.size), icon = {}) {
                Text(modeLabel(m), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun EmptyChatHint(mode: String) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("🤖", fontSize = 40.sp)
        Spacer(Modifier.height(8.dp))
        Text(when (mode) { "ask" -> stringResource(R.string.hint_ask); "plan" -> stringResource(R.string.hint_plan); else -> stringResource(R.string.hint_agent) },
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.hint_mentions), color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun MessageItem(m: MessageEntity, chatRunning: Boolean, onApply: ((String, String?) -> Unit)?, onRestore: () -> Unit) {
    val app = PocketAgentApp.instance
    when (m.role) {
        "user" -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            val atts = remember(m.attachmentsJson) { m.attachmentsJson?.let { runCatching { AppJson.decodeFromString(attListSer, it) }.getOrNull() } ?: emptyList() }
            atts.filter { it.mime.startsWith("image/") }.forEach { a ->
                val bmp = remember(a.path) { runCatching { BitmapFactory.decodeFile(a.path, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull() }
                if (bmp != null) Image(bmp.asImageBitmap(), a.name, contentScale = ContentScale.Crop, modifier = Modifier.size(140.dp).clip(RoundedCornerShape(12.dp)).padding(bottom = 4.dp))
            }
            val g = LocalGlass.current
            Box(Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp))
                .background(Brush.linearGradient(listOf(g.accent.primary.copy(alpha = if (g.dark) 0.38f else 0.22f), g.accent.secondary.copy(alpha = if (g.dark) 0.22f else 0.14f))))
                .border(1.dp, g.stroke, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp))) {
                SelectionContainer {
                    Text(m.content, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                atts.filterNot { it.mime.startsWith("image/") }.forEach { Text("📄 ${it.name}  ", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline) }
                if (!m.extraContext.isNullOrBlank()) Text("📎 " + stringResource(R.string.context_attached) + "  ", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                if (m.hasCheckpoint) TextButton(onClick = onRestore, enabled = !chatRunning, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("⏪ " + stringResource(R.string.restore_checkpoint), fontSize = 11.sp)
                }
            }
        }
        "assistant" -> Column {
            AssistantMark()
            Spacer(Modifier.height(6.dp))
            MarkdownText(m.content, onApply = onApply)
            if (m.outputTokens > 0 || m.inputTokens > 0) Ltr {
                Text("↑${fmtTokens(m.inputTokens)} ↓${fmtTokens(m.outputTokens)}", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
            }
        }
        "tool" -> {
            if (m.changeJson != null) {
                val change = remember(m.changeJson) { runCatching { AppJson.decodeFromString(FileChange.serializer(), m.changeJson) }.getOrNull() }
                if (change != null) Column {
                    if (m.toolName?.startsWith("🤖") == true) Text("🤖 " + stringResource(R.string.subagent_change), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    DiffCard(change, m.changeStatus, onAccept = { app.agent.decideChange(m.id, true) }, onReject = { app.agent.decideChange(m.id, false) })
                }
            } else ToolCard(m)
        }
        else -> Text(m.content, style = MaterialTheme.typography.labelMedium,
            color = if (m.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(4.dp))
    }
}

@Composable
private fun ToolCard(m: MessageEntity) {
    var open by remember { mutableStateOf(false) }
    val argsSummary = remember(m.toolArgs) {
        runCatching {
            val o = AppJson.parseToJsonElement(m.toolArgs ?: "{}") as kotlinx.serialization.json.JsonObject
            o.entries.joinToString(", ") { (k, v) -> "$k=" + v.toString().trim('"').replace("\n", " ").take(40) }
        }.getOrDefault("")
    }
    val icon = when {
        m.isError -> "⚠"; m.toolName == "spawn_subagent" -> "🤖"; m.toolName == "run_command" || m.toolName == "run_diagnostics" -> "▶"
        m.toolName?.contains("__") == true -> "🔌"; else -> "🔧"
    }
    val rot by androidx.compose.animation.core.animateFloatAsState(if (open) 90f else 0f, label = "chev")
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp, onClick = { open = !open }) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Ltr {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).background((if (m.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary).copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center) { Text(icon, fontSize = 12.sp) }
                    Spacer(Modifier.width(8.dp))
                    Text(m.toolName ?: "", fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        color = if (m.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(6.dp))
                    Text(argsSummary, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp).rotate(rot), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            androidx.compose.animation.AnimatedVisibility(open) {
                Column {
                    Spacer(Modifier.height(6.dp))
                    if (m.toolName == "spawn_subagent") MarkdownText(m.content) else CodeBlock(m.content, maxChars = 8000)
                }
            }
        }
    }
}

@Composable
private fun AssistantMark() {
    val g = LocalGlass.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(Brush.linearGradient(listOf(g.accent.primary, g.accent.secondary))), contentAlignment = Alignment.Center) {
            Text("✦", color = Color.White, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Modern AI composer: rounded multi-line input, attach, model chip, mode chip (project chats), send/stop. */
@Composable
private fun Composer(
    input: TextFieldValue, onInput: (TextFieldValue) -> Unit, general: Boolean, isRunning: Boolean, canSend: Boolean,
    providerLabel: String, providerBrand: Int?, model: String, mode: String,
    onModel: () -> Unit, onMode: (String) -> Unit, onAttachImage: () -> Unit, onAttachFile: () -> Unit, onMention: () -> Unit,
    onStop: () -> Unit, onSend: () -> Unit,
) {
    val g = LocalGlass.current
    var attachMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .clip(RoundedCornerShape(28.dp)).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).border(1.dp, g.stroke, RoundedCornerShape(28.dp))
        .padding(horizontal = 8.dp, vertical = 6.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp, max = 200.dp).padding(horizontal = 10.dp, vertical = 10.dp)) {
            if (input.text.isEmpty()) Text(stringResource(if (general) R.string.ask_anything else R.string.input_hint_mentions), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            androidx.compose.foundation.text.BasicTextField(input, onInput, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                Box(Modifier.size(38.dp).clip(CircleShape).background(g.cardStrong).clickable { attachMenu = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Add, stringResource(R.string.attach), Modifier.size(20.dp))
                }
                DropdownMenu(attachMenu, { attachMenu = false }) {
                    DropdownMenuItem(text = { Text("🖼 " + stringResource(R.string.attach_image)) }, onClick = { attachMenu = false; onAttachImage() })
                    DropdownMenuItem(text = { Text("📄 " + stringResource(R.string.attach_file)) }, onClick = { attachMenu = false; onAttachFile() })
                    if (!general) DropdownMenuItem(text = { Text("@ " + stringResource(R.string.mention_context)) }, onClick = { attachMenu = false; onMention() })
                }
            }
            Spacer(Modifier.width(6.dp))
            // model chip
            Row(Modifier.weight(1f, fill = false).clip(CircleShape).background(g.cardStrong).clickable(onClick = onModel).padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (providerBrand != null) androidx.compose.foundation.Image(painterResource(providerBrand), null, Modifier.size(16.dp).clip(CircleShape).background(Color.White).padding(1.dp))
                else Text("✦", fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                Ltr { Text(model.ifBlank { providerLabel }, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (!general) {
                Spacer(Modifier.width(6.dp))
                Box {
                    Row(Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)).clickable(enabled = !isRunning) { modeMenu = true }
                        .padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(when (mode) { "ask" -> "💬 "; "plan" -> "🗺 "; else -> "⚡ " } + modeLabel(mode), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(modeMenu, { modeMenu = false }) {
                        listOf("ask" to "💬", "plan" to "🗺", "agent" to "⚡").forEach { (m, e) ->
                            DropdownMenuItem(text = { Text("$e  " + modeLabel(m)) }, onClick = { modeMenu = false; onMode(m) },
                                trailingIcon = { if (m == mode) Icon(Icons.Default.Check, null) })
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            SendButton(enabled = canSend, running = isRunning, onStop = onStop, onSend = onSend)
        }
    }
}

/** "Apply" on a chat code block: replace the file or merge with AI ("smart apply"), preview as a diff, then accept/reject. */
@Composable
fun ApplyCodeDialog(project: String, providerId: String?, model: String?, code: String, path0: String?, onDone: () -> Unit) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var path by remember { mutableStateOf(path0 ?: "") }
    var preview by remember { mutableStateOf<FileChange?>(null) }
    var busy by remember { mutableStateOf(false) }
    var streamed by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    val root = app.projects.dir(project)
    fun target() = File(root, path.trim().removePrefix("/")).canonicalFile
    fun valid() = path.isNotBlank() && target().path.startsWith(root.canonicalPath + File.separator)

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.apply_code)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(path, { path = it; preview = null }, label = { Text(stringResource(R.string.target_file)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (preview == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = valid() && !busy, onClick = {
                            val f = target()
                            preview = FileChange(f.relativeTo(root.canonicalFile).invariantSeparatorsPath, "write", if (f.isFile) f.readText() else null, code.trimEnd() + "\n")
                        }) { Text(stringResource(R.string.replace_file)) }
                        Button(enabled = valid() && !busy && target().isFile, onClick = {
                            busy = true; streamed = ""; err = null
                            scope.launch {
                                try {
                                    val f = target(); val orig = withContext(Dispatchers.IO) { f.readText() }
                                    val out = app.agent.quick(providerId, model,
                                        "You apply a code edit to a file. Merge the EDIT into the ORIGINAL file and output ONLY the complete updated file content. No explanations, no markdown fences. Keep everything not touched by the edit unchanged; '...' or '// existing code' markers in the edit mean unchanged code.",
                                        "File: $path\n<ORIGINAL>\n$orig\n</ORIGINAL>\n<EDIT>\n$code\n</EDIT>", 16000) { d -> streamed += d }
                                    preview = FileChange(f.relativeTo(root.canonicalFile).invariantSeparatorsPath, "edit", orig, stripFences(out).trimEnd() + "\n")
                                } catch (e: Exception) { err = e.message }
                                busy = false
                            }
                        }) { Text("✨ " + stringResource(R.string.smart_apply)) }
                    }
                    if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); if (streamed.isNotEmpty()) CodeBlock(streamed.takeLast(1500)) }
                    err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                } else {
                    DiffCard(preview!!, "pending", onAccept = {
                        val p = preview!!
                        try { File(root, p.path).apply { parentFile?.mkdirs() }.writeText(p.newText ?: ""); Toast.makeText(context, R.string.accepted, Toast.LENGTH_SHORT).show() }
                        catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
                        onDone()
                    }, onReject = { preview = null })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone, enabled = !busy) { Text(stringResource(R.string.close)) } },
    )
}

fun stripFences(s: String): String {
    val t = s.trim()
    if (!t.startsWith("```")) return s
    return t.substringAfter('\n').removeSuffix("```").trimEnd().removeSuffix("```")
}

@Composable
fun ModelPickerDialog(currentProvider: String?, currentModel: String, onDismiss: () -> Unit, onPick: (String, String) -> Unit) {
    val app = PocketAgentApp.instance
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    var pid by remember { mutableStateOf(currentProvider?.ifBlank { null } ?: providers.firstOrNull()?.id) }
    var model by remember { mutableStateOf(currentModel) }
    val p = providers.firstOrNull { it.id == pid }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pick_model)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.provider), style = MaterialTheme.typography.labelLarge)
                providers.forEach { pr ->
                    Row(Modifier.fillMaxWidth().clickable { pid = pr.id; model = pr.model }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(pid == pr.id, { pid = pr.id; model = pr.model }); Text(pr.name)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val options = ((p?.models ?: emptyList()) + listOfNotNull(p?.model)).distinct()
                options.take(80).forEach { mm ->
                    Ltr {
                        Text(mm, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                            color = if (mm == model) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth().clickable { model = mm }.padding(vertical = 6.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = pid != null && model.isNotBlank(), onClick = { onPick(pid!!, model.trim()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
