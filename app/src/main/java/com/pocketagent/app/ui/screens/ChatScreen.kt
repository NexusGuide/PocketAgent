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
import android.widget.Toast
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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.pocketagent.app.util.*
import com.pocketagent.app.ui.theme.forContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

fun fmtTokens(n: Long): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1000 -> String.format(java.util.Locale.US, "%.1fk", n / 1000.0)
    else -> n.toString()
}

private val attListSer = ListSerializer(Attachment.serializer())

/** Text to pre-fill in a chat's composer the first time it opens (e.g. from a home suggestion). */
object ChatDrafts {
    private val drafts = java.util.concurrent.ConcurrentHashMap<Long, String>()
    fun put(chatId: Long, text: String) { drafts[chatId] = text }
    fun take(chatId: Long): String? = drafts.remove(chatId)
}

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
    // v1.4: to-do list (todo_write), queued steering messages
    val todoMap by app.agent.todos.lists.collectAsStateWithLifecycle()
    LaunchedEffect(chatId) { withContext(Dispatchers.IO) { app.agent.todos.get(chatId) } }
    val todoItems = todoMap[chatId].orEmpty()
    val queuedMap by app.agent.steer.pending.collectAsStateWithLifecycle()
    val queued = queuedMap[chatId].orEmpty()
    val streamText = streamingMap[chatId]
    val agentStatus = statusMap[chatId]
    val subs = subMap[chatId].orEmpty()
    var input by remember { mutableStateOf(ChatDrafts.take(chatId).let { TextFieldValue(it ?: "", TextRange(it?.length ?: 0)) }) }
    val atts = rememberComposerAttachments()
    val voice = rememberVoiceInput { t -> input = TextFieldValue(t, TextRange(t.length)) }
    var showModelPicker by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var applyReq by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var restoreMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var reviewPick by remember { mutableStateOf<com.pocketagent.app.agent.SlashCommands.Action.Review?>(null) }
    val listState = rememberLazyListState()
    val c = chat
    val project = c?.projectName
    val selection = project?.let { selections[it] }

    var projectFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var projectDirs by remember { mutableStateOf<List<String>>(emptyList()) }
    // v1.4 batch 2: @chat / @rule suggestions and slash commands (built-ins, custom commands, skills)
    var otherChats by remember { mutableStateOf<List<Pair<Long, String>>>(emptyList()) }
    var ruleNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var slashCommands by remember { mutableStateOf(com.pocketagent.app.agent.SlashCommands.builtins) }
    LaunchedEffect(project) {
        if (project != null && !AgentManager.isGeneral(project)) withContext(Dispatchers.IO) {
            projectFiles = app.projects.listFiles(project); projectDirs = app.projects.listDirs(project)
            val root = app.projects.dir(project)
            otherChats = dao.otherChats(project, chatId).map { it.id to it.title.ifBlank { "#" + it.id } }
            ruleNames = runCatching { com.pocketagent.app.agent.ContextSources.ruleNames(com.pocketagent.app.agent.Rules.loadProjectRules(root)) }.getOrDefault(emptyList())
            slashCommands = com.pocketagent.app.agent.SlashCommands.all(com.pocketagent.app.agent.SlashCommands.loadCustom(root), app.agent.skills.list(root))
        } else if (project != null) slashCommands = com.pocketagent.app.agent.SlashCommands.builtins.filter { it.name == "new" || it.name == "compact" }
    }
    val planStates by app.agent.plans.states.collectAsStateWithLifecycle()
    LaunchedEffect(chatId) { withContext(Dispatchers.IO) { app.agent.plans.get(chatId) } }
    val planState = planStates[chatId]

    val visible = remember(messages) { messages.filter { !(it.role == "assistant" && it.content.isBlank()) } }
    val byId = remember(visible) { visible.associateBy { it.id } }
    val segments = remember(visible) { ChatTimeline.segments(visible.map { it.toRunMsg() }) }
    // v1.4: the to-do card is pinned to the run that last wrote the list
    val todoSegKey = remember(segments) { segments.lastOrNull { it is ChatTimeline.Run && it.msgs.any { m -> m.toolName == "todo_write" && !m.isError } }?.key }
    val pendingQuestion = remember(visible) { visible.lastOrNull { it.toolName == com.pocketagent.app.agent.AskUser.TOOL && it.changeStatus == "pending" } }
    // v1.3.2: a Termux problem shows only as a compact banner under the run whose command (from THIS chat) failed
    val termuxBanner by app.exec.banner.collectAsStateWithLifecycle()
    val bannerAnchor = remember(segments) {
        com.pocketagent.app.termux.TermuxBanner.anchor(segments.map { seg -> if (seg is ChatTimeline.Run) seg.msgs.map { it.toolName } else emptyList() })
    }
    val liveCmds by app.agent.liveCommand.collectAsStateWithLifecycle()
    val waitMap by app.agent.approvalWait.collectAsStateWithLifecycle()
    val s by app.settings.state.collectAsStateWithLifecycle()
    // v1.3.2: also follows the working row and the keyboard opening
    val imeBottom = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current)
    LaunchedEffect(segments.size, visible.size, streamText?.length, agentStatus, subs.size, isRunning, imeBottom > 0, queued.size) {
        val last = com.pocketagent.app.util.WorkingRow.lastIndex(segments.size, isRunning, visible.isEmpty() && !isRunning) + queued.size
        if (last >= 0) { if (streamText != null) listState.scrollToItem(last) else listState.animateScrollToItem(last) }
    }
    val provider = providers.firstOrNull { it.id == c?.providerId }
    // v1.4: after Stop, messages that were still queued come back into the composer
    val returned by app.agent.returnedDrafts.collectAsStateWithLifecycle()
    val returnedMsg = stringResource(R.string.steer_returned)
    LaunchedEffect(returned[chatId]) {
        app.agent.takeReturnedDraft(chatId)?.let { t ->
            val nt = if (input.text.isBlank()) t else input.text.trimEnd() + "\n" + t
            input = TextFieldValue(nt, TextRange(nt.length))
            Toast.makeText(context, returnedMsg, Toast.LENGTH_SHORT).show()
        }
    }

    val general = project?.let { AgentManager.isGeneral(it) } == true
    // Persian chat in an English UI: the composer hint follows the conversation's language
    val faPlaceholder = remember(visible.lastOrNull { it.role == "user" }?.id, general) {
        val lastUser = visible.lastOrNull { it.role == "user" }?.content
        if (lastUser != null && Bidi.hasRtl(lastUser) && context.resources.configuration.locales[0]?.language != "fa") {
            val cfg = android.content.res.Configuration(context.resources.configuration).apply { setLocale(java.util.Locale("fa")) }
            context.createConfigurationContext(cfg).getString(if (general) R.string.ask_anything else R.string.input_hint_mentions)
        } else null
    }
    // v1.2 hotfix: a Persian conversation shows its run lines, cards and buttons in Persian even when the app is in English
    val faChat = remember(visible.lastOrNull { it.role == "user" }?.id) {
        val lastUser = visible.lastOrNull { it.role == "user" }?.content
        lastUser != null && Bidi.hasRtl(lastUser) && context.resources.configuration.locales[0]?.language != "fa"
    }
    // approvals of this chat are shown inline (not as a dialog) while it is on screen
    val confirmQueue by app.agent.confirmQueue.collectAsStateWithLifecycle()
    val confirmReq = confirmQueue.firstOrNull { it.chatId == chatId }
    DisposableEffect(chatId) {
        app.agent.visibleChat.value = chatId
        onDispose { if (app.agent.visibleChat.value == chatId) app.agent.visibleChat.value = null }
    }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // multi-select
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    var editing by remember { mutableStateOf<MessageEntity?>(null) }
    val selectable = remember(visible) { visible.filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() } }
    val lastAssistantId = remember(visible) { visible.lastOrNull { it.role == "assistant" && it.content.isNotBlank() }?.id }
    fun exitSelection() { selecting = false; selectedIds = emptySet() }
    androidx.activity.compose.BackHandler(selecting) { exitSelection() }
    androidx.activity.compose.BackHandler(drawer.isOpen && !selecting) { scope.launch { drawer.close() } }
    val copiedMsg = stringResource(R.string.copied)
    fun copyText(t: String, toast: Boolean = true) { clipboard.setText(androidx.compose.ui.text.AnnotatedString(t)); if (toast) Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show() }
    fun shareText(t: String) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, t)
        runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }
    }
    fun selectedText() = com.pocketagent.app.util.ChatExport.plain(selectable.filter { it.id in selectedIds }.map { com.pocketagent.app.util.ChatExport.Msg(it.role, it.content) })

    AppDrawer(nav, drawer, currentChatId = chatId, currentSection = 0, gesturesEnabled = general && !selecting) {
        Column(Modifier.fillMaxSize().imePadding()) {
            if (selecting) SelectionBar(selectedIds.size, selectedIds.size == selectable.size && selectable.isNotEmpty(), onClose = { exitSelection() },
                onToggleAll = { selectedIds = if (selectedIds.size == selectable.size) emptySet() else selectable.map { it.id }.toSet() })
            else Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), { nav.popBackStack() }, size = 38.dp)
                if (general) { Spacer(Modifier.width(8.dp)); GlassIconButton(painterResource(R.drawable.ic_line_menu), stringResource(R.string.conversations), { scope.launch { drawer.open() } }, size = 38.dp) }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    val title = c?.title?.ifBlank { null } ?: stringResource(R.string.new_chat)
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall.forContent(title))
                    if (c != null) Ltr {
                        Text((if (general) "" else c.projectName + " · ") + "↑${fmtTokens(c.inputTokens)}  ↓${fmtTokens(c.outputTokens)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                    DropdownMenu(menu, { menu = false }) {
                        MenuItem(stringResource(R.string.rename_chat), R.drawable.ic_line_edit) { menu = false; renaming = true }
                        MenuItem(stringResource(R.string.select_messages), R.drawable.ic_line_select, enabled = selectable.isNotEmpty()) { menu = false; selecting = true }
                        MenuItem(stringResource(R.string.compact_now), R.drawable.ic_line_zap, enabled = !isRunning) { menu = false; app.agent.compactNow(chatId) }
                        if (!general) MenuItem(stringResource(R.string.open_files), R.drawable.ic_line_folder) { menu = false; c?.let { nav.navigate(com.pocketagent.app.ui.Routes.project(it.projectName)) } }
                    }
                }
            }
            PersianIf(faChat) {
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
                // v1.2: each user message is followed by ONE run block (live status line → step panel, approvals, answer, changed files)
                items(segments, key = { it.key }) { seg ->
                    @Composable fun msgRow(m: MessageEntity) {
                        val canSelect = (m.role == "user" || m.role == "assistant") && m.content.isNotBlank()
                        SelectableRow(selecting, canSelect, m.id in selectedIds, onToggle = { selectedIds = if (m.id in selectedIds) selectedIds - m.id else selectedIds + m.id }) {
                            MessageItem(m, isRunning, onApply = if (general) null else { code, path -> applyReq = code to path }, onRestore = { restoreMsg = m },
                                showTokens = s.showMsgTokens,
                                actions = if (selecting) null else MessageActionsSpec(
                                    onCopy = { copyText(m.content, toast = false) }, onShare = { shareText(m.content) },
                                    onRegenerate = if (m.role == "assistant" && m.id == lastAssistantId && !isRunning) ({ app.agent.regenerate(chatId) }) else null,
                                    onEdit = if (m.role == "user" && !isRunning) ({ editing = m }) else null,
                                    onSelect = { selecting = true; selectedIds = setOf(m.id) }))
                        }
                    }
                    when (seg) {
                        is ChatTimeline.User -> byId[seg.msg.id]?.let { msgRow(it) }
                        is ChatTimeline.Run -> {
                            val last = seg === segments.lastOrNull()
                            val liveNow = isRunning && last
                            val sum = remember(seg, liveNow) { RunSummary.build(seg.user, seg.msgs, liveNow) }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                RunBlock(seg.key, seg.user?.let { byId[it.id] }, sum, byId,
                                    LiveRun(liveNow, agentStatus, if (liveNow) streamText else null, if (liveNow) liveCmds[chatId] else null,
                                        if (last) waitMap[chatId]?.first ?: 0L else 0L, if (liveNow) waitMap[chatId]?.second else null), s.stepDetails,
                                    onContinue = if (last && StepLimit.canContinue(seg.msgs, isRunning)) ({ app.agent.continueRun(chatId) }) else null,
                                    answer = { m -> msgRow(m) },
                                    onRetry = if (last && !isRunning) ({ app.agent.continueRun(chatId) }) else null,
                                    todoCard = if (seg.key == todoSegKey && todoItems.isNotEmpty()) ({ TodoProgressCard(chatId, todoItems, liveNow) }) else null,
                                    reviewCard = if (general) null else ({ sid -> ReviewFindingsCard(chatId, sid, isRunning) }),
                                    prPushCard = if (general) null else ({ t -> PrPushCard(chatId, t, isRunning) }),
                                    planCard = if (general) null else ({ path ->
                                        PlanCard(path, pinned = planState?.path == path && planState.pinned, canBuild = !isRunning,
                                            onBuild = { scope.launch { if (!app.agent.buildPlan(chatId, path)) Toast.makeText(context, R.string.plan_missing, Toast.LENGTH_SHORT).show() } },
                                            onEdit = { c?.let { nav.navigate(com.pocketagent.app.ui.Routes.editor(it.projectName, path)) } },
                                            onUnpin = { scope.launch(Dispatchers.IO) { app.agent.unpinPlan(chatId) } })
                                    }))
                                if (liveNow && subs.isNotEmpty()) SubagentsCard(chatId, subs)
                                if (bannerAnchor >= 0 && seg === segments.getOrNull(bannerAnchor))
                                    com.pocketagent.app.termux.TermuxBanner.visible(termuxBanner, chatId, general, true)?.let { iss ->
                                        com.pocketagent.app.ui.components.TermuxChatBanner(iss, onDismiss = { app.exec.dismissBanner(chatId, iss) })
                                    }
                            }
                        }
                    }
                }
                // v1.3.2: persistent working row while the run is active (state-driven; hidden only when the run ends/stops)
                if (com.pocketagent.app.util.WorkingRow.visible(isRunning)) item(key = "working-row") {
                    WorkingRowView(agentStatus, visible.lastOrNull { it.role == "user" }?.createdAt)
                }
                // v1.4 steering: messages waiting for the agent's next step
                items(queued, key = { "queued-" + it.id }) { q ->
                    QueuedBubble(q) {
                        app.agent.unqueue(chatId, q.id)?.let { t -> val nt = if (input.text.isBlank()) t else input.text.trimEnd() + "\n" + t; input = TextFieldValue(nt, TextRange(nt.length)) }
                    }
                }
            }
            // editor selection chip (attachments live inside the composer)
            if (selection != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                InputChip(selected = true, onClick = { app.agent.pendingSelection.value = app.agent.pendingSelection.value - project },
                    label = { Text("✂ " + selection.lineSequence().first().take(40), fontSize = 12.sp) }, trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(14.dp)) })
            }
            // @-mention suggestions
            val token = Mentions.activeToken(input.text, input.selection.start)
            val suggestions = remember(token, projectFiles, projectDirs, otherChats, ruleNames) { mentionSuggestions(token, projectFiles, projectDirs, otherChats, ruleNames) }
            // v1.4 batch 2: slash commands popup while the composer holds only "/word"
            val slashToken = if (isRunning) null else com.pocketagent.app.agent.SlashCommands.activeToken(input.text, input.selection.start)
            val slashItems = remember(slashToken, slashCommands) { com.pocketagent.app.agent.SlashCommands.suggest(slashToken, slashCommands) }
            if (slashItems.isNotEmpty()) SlashPopup(slashItems, onPick = { cmd ->
                val t = "/" + cmd.name + " "
                input = TextFieldValue(t, TextRange(t.length))
            }, modifier = Modifier.padding(horizontal = 8.dp))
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
            confirmReq?.takeIf { it.chatId == chatId }?.let { ConfirmRequestCard(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
            // v1.3.2: no proactive Termux card above the composer (problems show as a banner under the failed run)
            // first agent run: suggest letting the app keep working in the background
            if (!general && isRunning && !s.bgTipDismissed) BackgroundTipCard(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            if (selecting) SelectionActions(enabled = selectedIds.isNotEmpty(), onCopy = { copyText(selectedText()); exitSelection() }, onShare = { shareText(selectedText()) })
            else Composer(
                input = input, onInput = { input = it }, general = general, isRunning = isRunning,
                canSend = (if (isRunning) input.text.isNotBlank() else atts.canSend(input.text)) && providers.isNotEmpty(),
                preparing = atts.preparing, attachments = atts, voice = voice,
                providerLabel = provider?.name ?: stringResource(R.string.no_provider), providerBrand = brandIcon(provider?.type), model = c?.model ?: "",
                mode = c?.mode ?: "agent", onModel = { showModelPicker = true },
                onMode = { m -> c?.let { scope.launch { dao.updateChat(it.copy(mode = m)) } } },
                onMention = { val t = input.text + (if (input.text.isEmpty() || input.text.endsWith(" ")) "@" else " @"); input = TextFieldValue(t, TextRange(t.length)) },
                onStop = { app.agent.stop(chatId) },
                placeholder = when {
                    isRunning && pendingQuestion != null -> stringResource(R.string.ask_composer_hint)
                    isRunning -> stringResource(R.string.composer_steer_hint)
                    else -> faPlaceholder
                },
                onSend = {
                    val t = input.text.trim()
                    // v1.4: while the agent runs, Send answers a waiting question or queues the text for the next step (Stop is separate)
                    if (isRunning) {
                        if (t.isNotEmpty()) { voice.cancel(); input = TextFieldValue(""); scope.launch { app.agent.composerSend(chatId, t) } }
                    } else if (com.pocketagent.app.agent.SlashCommands.resolve(t, slashCommands) != null) {
                        // v1.4 batch 2: slash commands
                        voice.cancel(); input = TextFieldValue("")
                        when (val a = com.pocketagent.app.agent.SlashCommands.resolve(t, slashCommands)!!) {
                            is com.pocketagent.app.agent.SlashCommands.Action.SwitchMode -> scope.launch {
                                dao.chat(chatId)?.let { dao.updateChat(it.copy(mode = a.mode)) }
                                if (a.followUp != null) app.agent.send(chatId, a.followUp, atts.takeReady(), selection)
                                else Toast.makeText(context, context.getString(R.string.slash_mode_switched, modeName(context, a.mode)), Toast.LENGTH_SHORT).show()
                            }
                            com.pocketagent.app.agent.SlashCommands.Action.Compact -> app.agent.compactNow(chatId)
                            is com.pocketagent.app.agent.SlashCommands.Action.NewChat -> scope.launch {
                                val cc = c ?: return@launch
                                val id = if (AgentManager.isGeneral(cc.projectName)) newGeneralChat(a.prompt) else newChat(cc.projectName, cc.mode, a.prompt)
                                nav.navigate(com.pocketagent.app.ui.Routes.chat(id))
                            }
                            is com.pocketagent.app.agent.SlashCommands.Action.Prompt -> app.agent.send(chatId, a.display, atts.takeReady(), selection, context = a.context)
                            // v1.4 batch 3: the dedicated review pass (scope picked in a small sheet when not typed)
                            is com.pocketagent.app.agent.SlashCommands.Action.Review ->
                                if (a.scope != null) app.agent.startReview(chatId, a.scope, a.extra, a.display) else reviewPick = a
                        }
                    } else if (atts.canSend(t)) {
                        voice.cancel()
                        app.agent.send(chatId, t, atts.takeReady(), selection); input = TextFieldValue("")
                    }
                },
            )
            }
        }
    }

    if (showModelPicker && c != null) ModelPickerDialog(c.providerId, c.model ?: "", onDismiss = { showModelPicker = false },
        currentEffort = com.pocketagent.app.llm.Effort.of(c.effort),
        onPickEffort = { e -> app.settings.lastEffort = e; scope.launch { dao.setEffort(chatId, e.key) } }) { pid, model ->
        showModelPicker = false
        scope.launch { dao.chat(chatId)?.let { dao.updateChat(it.copy(providerId = pid, model = model)) } }
    }
    if (renaming && c != null) TextInputDialog(stringResource(R.string.rename_chat), stringResource(R.string.name), c.title, stringResource(R.string.save),
        onConfirm = { t -> renaming = false; scope.launch { dao.rename(chatId, t) } }, onDismiss = { renaming = false })
    editing?.let { m ->
        var text by remember(m.id) { mutableStateOf(m.content) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(stringResource(R.string.edit_resend)) }, text = {
            Column {
                OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.forContent(text).copy(textDirection = TextDirection.Content))
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.edit_resend_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, confirmButton = {
            TextButton(enabled = text.isNotBlank() && !isRunning, onClick = { editing = null; app.agent.editAndResend(m.id, text) }) { Text(stringResource(R.string.send)) }
        }, dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } })
    }
    // v1.4 batch 3: /review without a scope → pick what to review
    reviewPick?.let { a ->
        ReviewScopeDialog(onPick = { sc -> reviewPick = null; app.agent.startReview(chatId, sc, a.extra, a.display) }, onDismiss = { reviewPick = null })
    }
    restoreMsg?.let { m ->
        // v1.2: restore files only, or files + rewind the chat to that message (its text goes back into the composer)
        fun restore(rewind: Boolean) {
            restoreMsg = null
            scope.launch {
                try {
                    val (n, text) = app.agent.restoreCheckpoint(m.id, rewind)
                    if (text != null) input = TextFieldValue(text, TextRange(text.length))
                    Toast.makeText(context, context.getString(R.string.restored_n, n), Toast.LENGTH_SHORT).show()
                } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
            }
        }
        AlertDialog(onDismissRequest = { restoreMsg = null }, title = { Text(stringResource(R.string.restore_checkpoint)) },
            text = { Text(stringResource(R.string.restore_checkpoint_msg)) },
            confirmButton = { TextButton(onClick = { restore(true) }) { Text(stringResource(R.string.restore_and_rewind)) } },
            dismissButton = { Row {
                TextButton(onClick = { restore(false) }) { Text(stringResource(R.string.restore_files_only)) }
                TextButton(onClick = { restoreMsg = null }) { Text(stringResource(R.string.cancel)) }
            } })
    }
    applyReq?.let { (code, path) ->
        if (c != null) ApplyCodeDialog(c.projectName, c.providerId, c.model, code, path) { applyReq = null }
    }
}

private fun modeName(context: android.content.Context, mode: String) = context.getString(when (mode) { "ask" -> R.string.mode_ask; "plan" -> R.string.mode_plan; else -> R.string.mode_agent })

/** Suggestions for an @-token: kinds, then fuzzy file/folder matches. Returns (label, text to insert). */
fun mentionSuggestions(token: String?, files: List<String>, dirs: List<String>, chats: List<Pair<Long, String>> = emptyList(), rules: List<String> = emptyList()): List<Pair<String, String>> {
    if (token == null || !token.startsWith("@")) return emptyList()
    val t = token.drop(1)
    fun fuzzy(q: String, list: List<String>) = list.mapNotNull { p -> Mentions.fuzzyScore(q, p)?.let { p to it } }.sortedByDescending { it.second }.take(30).map { it.first }
    return when {
        t.startsWith("file:") -> fuzzy(t.removePrefix("file:"), files).map { "📄 $it" to "@file:$it " }
        t.startsWith("folder:") -> fuzzy(t.removePrefix("folder:"), dirs).map { "📁 $it/" to "@folder:$it " }
        t.startsWith("web:") || t.startsWith("docs:") -> emptyList()
        t.startsWith("chat:") -> t.removePrefix("chat:").let { q -> chats.filter { (id, title) -> q.isEmpty() || title.contains(q, true) || id.toString().startsWith(q) } }
            .take(20).map { (id, title) -> "💬 $title" to "@chat:$id " }
        t.startsWith("rule:") -> fuzzy(t.removePrefix("rule:"), rules).map { "📏 $it" to "@rule:$it " }
        else -> {
            val kinds = listOf("file:" to "📄 @file:", "folder:" to "📁 @folder:", "codebase" to "🔎 @codebase", "git" to "± @git (diff)",
                "web:" to "🌐 @web:https://…", "docs:" to "📚 @docs:https://…", "selection" to "✂ @selection",
                "terminal" to "⌨ @terminal", "branch" to "⑂ @branch (diff vs main)", "chat:" to "💬 @chat:", "rule:" to "📏 @rule:")
                .filter { it.first.startsWith(t, ignoreCase = true) || t.isEmpty() }
                .map { (k, label) -> label to ("@" + k + if (k.endsWith(":")) "" else " ") }
            kinds + if (t.isNotEmpty()) fuzzy(t, files).take(12).map { "📄 $it" to "@file:$it " } else emptyList()
        }
    }
}

/** v1.3.2: animated dots + current step + elapsed time, shown at the bottom of the chat while the run is active. */
@Composable
private fun WorkingRowView(status: String?, startedAt: Long?) {
    val lang = com.pocketagent.app.ui.components.uiLang()
    val start = remember(startedAt) { startedAt ?: System.currentTimeMillis() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val t = rememberInfiniteTransition(label = "work")
    val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(3) { i -> Box(Modifier.size(5.dp).alpha(if (i == 1) a else 1.25f - a).clip(CircleShape).background(cs.primary)) }
        }
        Spacer(Modifier.width(10.dp))
        Text(com.pocketagent.app.util.WorkingRow.text(status, lang, now - start), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * v1.3.2: sub-agents as ONE collapsible line under the run (count + a status dot per sub-agent + chevron), collapsed by
 * default, expand state saved per chat. Rows show a short title ([SubTitles]); tapping a row shows its full task.
 */
@Composable
private fun SubagentsCard(chatId: Long, subs: List<com.pocketagent.app.agent.SubProgress>) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("chat_ui", android.content.Context.MODE_PRIVATE) }
    var expanded by remember(chatId) { mutableStateOf(prefs.getBoolean("subs_expanded_$chatId", false)) }
    var openId by remember { mutableStateOf<String?>(null) }
    val cs = MaterialTheme.colorScheme
    val titles = remember(subs.map { it.id to it.title }) { com.pocketagent.app.util.SubTitles.forAll(subs.map { it.task to it.title }) }
    fun dot(state: String) = when (state) { "done" -> Color(0xFF3DDC97); "error" -> cs.error; "queued" -> cs.outline; else -> cs.primary }
    val rot by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, label = "subs")
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.clip(RoundedCornerShape(50)).clickable {
            expanded = !expanded; prefs.edit().putBoolean("subs_expanded_$chatId", expanded).apply()
        }.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🤖", fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.subagents) + " · " + subs.count { it.state == "done" } + "/" + subs.size, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { subs.forEach { Box(Modifier.size(6.dp).clip(CircleShape).background(dot(it.state))) } }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp).rotate(rot), tint = cs.onSurfaceVariant)
        }
        androidx.compose.animation.AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                subs.forEachIndexed { i, s ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { openId = if (openId == s.id) null else s.id }.padding(horizontal = 6.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(dot(s.state)))
                            Spacer(Modifier.width(8.dp))
                            Text(titles.getOrElse(i) { s.task.take(40) }, style = MaterialTheme.typography.bodySmall.forContent(titles.getOrElse(i) { "" }), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(" · ${s.steps}" + (if (s.state == "running") " · " + statusLabel(s.status.ifBlank { null }) else ""), style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant, maxLines = 1)
                        }
                        if (openId == s.id) Text(s.task, style = MaterialTheme.typography.bodySmall.forContent(s.task), color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(start = 15.dp, top = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun statusLabel(s: String?): String = when (if (s?.startsWith("retrying") == true) "retrying" else s) {
    null, "thinking" -> stringResource(R.string.status_thinking)
    "awaiting_approval" -> stringResource(R.string.status_awaiting)
    "awaiting_connection" -> stringResource(R.string.status_awaiting_connection)
    "awaiting_answer" -> stringResource(R.string.status_awaiting_answer)
    "compacting" -> stringResource(R.string.status_compacting)
    "waiting_network" -> stringResource(R.string.status_waiting_network)
    "retrying" -> stringResource(R.string.status_retrying)
    "context" -> stringResource(R.string.status_context)
    "checkpoint" -> stringResource(R.string.status_checkpoint)
    "subagents" -> stringResource(R.string.status_subagents)
    else -> stringResource(R.string.status_tool, s ?: "")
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
private fun MessageItem(m: MessageEntity, chatRunning: Boolean, onApply: ((String, String?) -> Unit)?, onRestore: () -> Unit, showTokens: Boolean = false, actions: MessageActionsSpec? = null) {
    val app = PocketAgentApp.instance
    when (m.role) {
        "user" -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            val atts = remember(m.attachmentsJson) { m.attachmentsJson?.let { runCatching { AppJson.decodeFromString(attListSer, it) }.getOrNull() } ?: emptyList() }
            if (atts.isNotEmpty()) MessageAttachments(atts, Modifier.padding(bottom = 6.dp))
            val g = LocalGlass.current
            if (m.content.isNotBlank()) Box(Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp))
                .background(Brush.linearGradient(listOf(g.accent.primary.copy(alpha = if (g.dark) 0.38f else 0.22f), g.accent.secondary.copy(alpha = if (g.dark) 0.22f else 0.14f))))
                .border(1.dp, g.stroke, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp))) {
                SelectionContainer {
                    Text(m.content, modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyLarge.forContent(m.content).copy(textDirection = TextDirection.Content))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!m.extraContext.isNullOrBlank()) Text("📎 " + stringResource(R.string.context_attached) + "  ", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                if (m.hasCheckpoint) TextButton(onClick = onRestore, enabled = !chatRunning, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("⏪ " + stringResource(R.string.restore_checkpoint), fontSize = 11.sp)
                }
            }
            if (actions != null) MessageActionRow(actions, user = true)
        }
        "assistant" -> Column {
            AssistantMark()
            Spacer(Modifier.height(6.dp))
            MarkdownText(m.content, onApply = onApply)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (actions != null) MessageActionRow(actions, user = false)
                Spacer(Modifier.weight(1f))
                if (showTokens && (m.outputTokens > 0 || m.inputTokens > 0)) Ltr {
                    Text("↑${fmtTokens(m.inputTokens)} ↓${fmtTokens(m.outputTokens)}", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
        "tool" -> {
            if (m.toolName == "request_connection") ConnectionCard(m)
            else if (m.changeJson != null) {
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
    preparing: Boolean, attachments: ComposerAttachments, voice: VoiceInput,
    providerLabel: String, providerBrand: Int?, model: String, mode: String,
    onModel: () -> Unit, onMode: (String) -> Unit, onMention: () -> Unit,
    onStop: () -> Unit, onSend: () -> Unit, placeholder: String? = null,
) {
    val g = LocalGlass.current
    var attachMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .clip(RoundedCornerShape(24.dp)).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).border(1.dp, g.stroke, RoundedCornerShape(24.dp))
        .padding(horizontal = 8.dp, vertical = 6.dp)) {
        ComposerAttachmentStrip(attachments)
        Box(Modifier.fillMaxWidth().heightIn(min = 40.dp, max = 200.dp).padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (input.text.isEmpty()) Text(if (voice.listening) stringResource(R.string.voice_listening) else placeholder ?: stringResource(if (general) R.string.ask_anything else R.string.input_hint_mentions),
                color = if (voice.listening) Color(0xFFE5484D) else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            androidx.compose.foundation.text.BasicTextField(input, onInput, textStyle = MaterialTheme.typography.bodyLarge.forContent(input.text).copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                ComposerIcon(R.drawable.ic_line_plus, stringResource(R.string.attach), filled = true) { attachMenu = true }
                AttachMenu(attachMenu, { attachMenu = false }, onCamera = attachments::openCamera, onPhoto = attachments::pickPhotos, onFile = attachments::pickFiles,
                    onMention = if (general) null else onMention)
            }
            Spacer(Modifier.width(6.dp))
            ModelChip(model.ifBlank { null }?.let { ModelNames.short(it) } ?: providerLabel, providerBrand, onModel, Modifier.weight(1f, fill = false))
            // v1.3.2: no effort chip in the composer (Effort lives in the model sheet)
            if (!general) {
                Spacer(Modifier.width(6.dp))
                Box {
                    Row(Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)).clickable(enabled = !isRunning) { modeMenu = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
            if (!isRunning) { VoiceMicButton(voice) { input.text }; Spacer(Modifier.width(4.dp)) }
            // v1.4 steering: while the agent runs, a Send (queue) button appears next to Stop as soon as there is text
            androidx.compose.animation.AnimatedVisibility(isRunning && canSend) {
                Row { QueueSendButton(onSend); Spacer(Modifier.width(6.dp)) }
            }
            SendButton(enabled = canSend, running = isRunning, waiting = preparing && !isRunning, onStop = onStop, onSend = onSend)
        }
    }
}

/** v1.4: send while the agent runs — the message is queued for the next step. */
@Composable
private fun QueueSendButton(onSend: () -> Unit) {
    val g = LocalGlass.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(Modifier.size(38.dp).clip(CircleShape).background(Brush.linearGradient(listOf(g.accent.primary, g.accent.secondary)))
        .clickable { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove); onSend() }, contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_line_arrow_up), stringResource(R.string.queue_send), tint = Color.White, modifier = Modifier.size(19.dp))
    }
}

/** Callbacks for the small action row under a message (null = action hidden). */
class MessageActionsSpec(val onCopy: () -> Unit, val onShare: () -> Unit, val onRegenerate: (() -> Unit)?, val onEdit: (() -> Unit)?, val onSelect: () -> Unit)

/** Compact, subtle icon row under a message: copy · share · regenerate (assistant) / edit & resend (user) · select. */
@Composable
private fun MessageActionRow(a: MessageActionsSpec, user: Boolean) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1400); copied = false } }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        MsgAction(if (copied) R.drawable.ic_line_check else R.drawable.ic_line_copy, stringResource(R.string.copy)) { a.onCopy(); copied = true }
        if (user) a.onEdit?.let { MsgAction(R.drawable.ic_line_edit, stringResource(R.string.edit_resend), it) }
        MsgAction(R.drawable.ic_line_share, stringResource(R.string.share), a.onShare)
        if (!user) a.onRegenerate?.let { MsgAction(R.drawable.ic_line_regenerate, stringResource(R.string.regenerate), it) }
        MsgAction(R.drawable.ic_line_select, stringResource(R.string.select), a.onSelect)
    }
}

@Composable
private fun MsgAction(icon: Int, description: String, onClick: () -> Unit) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(Modifier.size(30.dp).clip(CircleShape).clickable { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove); onClick() },
        contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), description, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
    }
}

/** In selection mode: a round check at the start of each selectable message; taps anywhere on the row toggle it. */
@Composable
private fun SelectableRow(selecting: Boolean, selectable: Boolean, checked: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    if (!selecting) { content(); return }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent),
        verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp, end = 8.dp).size(22.dp), contentAlignment = Alignment.Center) {
            if (selectable) SelectDot(checked)
        }
        Box(Modifier.weight(1f)) {
            content()
            if (selectable) Box(Modifier.matchParentSize().clickable(onClick = onToggle))
        }
    }
}

@Composable
private fun SelectDot(checked: Boolean) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.size(20.dp).clip(CircleShape).background(if (checked) cs.primary else Color.Transparent)
        .border(1.5.dp, if (checked) cs.primary else cs.onSurfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
        if (checked) Icon(painterResource(R.drawable.ic_line_check), null, Modifier.size(13.dp), tint = cs.onPrimary)
    }
}

/** Top bar while selecting: close, "N selected", select all. */
@Composable
private fun SelectionBar(count: Int, all: Boolean, onClose: () -> Unit, onToggleAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(painterResource(R.drawable.ic_line_close), stringResource(R.string.close), onClose, size = 38.dp)
        Text(stringResource(R.string.n_selected, count), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
        Row(Modifier.clip(CircleShape).clickable(onClick = onToggleAll).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SelectDot(all)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.select_all), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Bottom bar while selecting: copy and share the selected messages. */
@Composable
private fun SelectionActions(enabled: Boolean, onCopy: () -> Unit, onShare: () -> Unit) {
    val g = LocalGlass.current
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .clip(RoundedCornerShape(24.dp)).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).border(1.dp, g.stroke, RoundedCornerShape(24.dp))
        .padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton(stringResource(R.string.copy), onCopy, Modifier.weight(1f), style = PillStyle.PRIMARY, enabled = enabled)
        PillButton(stringResource(R.string.share), onShare, Modifier.weight(1f), enabled = enabled)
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
fun ModelPickerDialog(currentProvider: String?, currentModel: String, onDismiss: () -> Unit,
                      currentEffort: com.pocketagent.app.llm.Effort? = null, onPickEffort: ((com.pocketagent.app.llm.Effort) -> Unit)? = null,
                      onPick: (String, String) -> Unit) {
    val app = PocketAgentApp.instance
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    var pid by remember { mutableStateOf(currentProvider?.ifBlank { null } ?: providers.firstOrNull()?.id) }
    var model by remember { mutableStateOf(currentModel) }
    var effort by remember { mutableStateOf(currentEffort ?: com.pocketagent.app.llm.Effort.DEFAULT) }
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
                if (onPickEffort != null) {
                    // v1.3.1: follows the model currently in the Model field (typed or picked); capsTick re-reads after "Try anyway"
                    var capsTick by remember { mutableIntStateOf(0) }
                    val m = model.trim()
                    val support = remember(p, m, capsTick) { p?.let { com.pocketagent.app.llm.EffortMap.support(it, m) } ?: com.pocketagent.app.llm.EffortSupport.UNSUPPORTED }
                    val canTry = p != null && m.isNotEmpty() && p.type != com.pocketagent.app.llm.ProviderType.DEEPSEEK
                    EffortSection(effort, support, onTryAnyway = if (canTry) ({ com.pocketagent.app.llm.EffortMemory.tryAnyway(p!!, m); capsTick++ }) else null) { effort = it }
                }
            }
        },
        confirmButton = { TextButton(enabled = pid != null && model.isNotBlank(), onClick = { onPickEffort?.invoke(effort); onPick(pid!!, model.trim()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** v1.3: effort label (Low … Max). */
@Composable
fun effortLabel(e: com.pocketagent.app.llm.Effort): String = stringResource(when (e) {
    com.pocketagent.app.llm.Effort.LOW -> R.string.effort_low
    com.pocketagent.app.llm.Effort.MEDIUM -> R.string.effort_medium
    com.pocketagent.app.llm.Effort.HIGH -> R.string.effort_high
    com.pocketagent.app.llm.Effort.EXTRA -> R.string.effort_extra
    com.pocketagent.app.llm.Effort.MAX -> R.string.effort_max
})

/** v1.3: "Effort" section of the model picker (like claude.ai): Low / Medium (Recommended) / High / Extra / Max (5× or more usage). */
@Composable
fun EffortSection(selected: com.pocketagent.app.llm.Effort, support: com.pocketagent.app.llm.EffortSupport, onTryAnyway: (() -> Unit)? = null,
                  onSelect: (com.pocketagent.app.llm.Effort) -> Unit) {
    val enabled = if (support == com.pocketagent.app.llm.EffortSupport.UNSUPPORTED) emptySet() else com.pocketagent.app.llm.Effort.values().toSet()
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.effort_title), style = MaterialTheme.typography.labelLarge)
    when (support) {
        com.pocketagent.app.llm.EffortSupport.UNKNOWN -> Text(stringResource(R.string.effort_maybe_ignored), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        com.pocketagent.app.llm.EffortSupport.UNSUPPORTED -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.effort_unsupported), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(top = 2.dp))
            if (onTryAnyway != null) TextButton(onClick = onTryAnyway) { Text(stringResource(R.string.effort_try_anyway), fontSize = 12.sp) }
        }
        else -> {}
    }
    Spacer(Modifier.height(4.dp))
    com.pocketagent.app.llm.Effort.values().forEach { e ->
        val on = e in enabled
        val alpha = if (on) 1f else 0.38f
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = on) { onSelect(e) }.padding(horizontal = 4.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(effortLabel(e), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            if (e == com.pocketagent.app.llm.Effort.MEDIUM) EffortBadge(stringResource(R.string.effort_recommended), MaterialTheme.colorScheme.primary, alpha)
            if (e == com.pocketagent.app.llm.Effort.MAX) EffortBadge(stringResource(R.string.effort_max_usage), Color(0xFFF5A524), alpha)
            Spacer(Modifier.weight(1f))
            if (e == selected) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha))
        }
    }
}

@Composable
private fun EffortBadge(text: String, color: Color, alpha: Float) {
    Spacer(Modifier.width(8.dp))
    Text(text, style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = alpha), maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.14f * alpha)).padding(horizontal = 6.dp, vertical = 2.dp))
}

