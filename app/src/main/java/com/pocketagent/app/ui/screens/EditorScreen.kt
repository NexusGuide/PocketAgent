package com.pocketagent.app.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.FileChange
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.util.Mentions
import kotlinx.coroutines.*
import java.io.File

/** One open editor tab with its own undo/redo history. Lives in [EditorSessions] so tabs survive navigation. */
class OpenTab(val project: String, val path: String) {
    var value by mutableStateOf<TextFieldValue?>(null)
    var original by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var ghost by mutableStateOf("")
    private val undoStack = ArrayDeque<TextFieldValue>()
    private val redoStack = ArrayDeque<TextFieldValue>()
    private var lastPush = 0L
    var historyVersion by mutableIntStateOf(0)
    val dirty get() = value != null && value!!.text != original
    val name get() = path.substringAfterLast('/')
    val ext get() = path.substringAfterLast('.', path.substringAfterLast('/').lowercase()).lowercase()
    val canUndo get() = historyVersion >= 0 && undoStack.isNotEmpty()
    val canRedo get() = historyVersion >= 0 && redoStack.isNotEmpty()

    fun change(new: TextFieldValue, forceSnapshot: Boolean = false) {
        val old = value
        if (old != null && old.text != new.text) {
            val now = System.currentTimeMillis()
            if (forceSnapshot || undoStack.isEmpty() || now - lastPush > 800) { undoStack.addLast(old); if (undoStack.size > 300) undoStack.removeFirst() }
            lastPush = now
            redoStack.clear(); ghost = ""; historyVersion++
        }
        value = new
    }
    fun undo() { val v = value ?: return; val p = undoStack.removeLastOrNull() ?: return; redoStack.addLast(v); value = p; lastPush = 0; ghost = ""; historyVersion++ }
    fun redo() { val v = value ?: return; val n = redoStack.removeLastOrNull() ?: return; undoStack.addLast(v); value = n; lastPush = 0; ghost = ""; historyVersion++ }

    fun load(root: File, context: android.content.Context) {
        val file = File(root, path)
        try {
            if (file.length() > 3_000_000) error = context.getString(R.string.file_too_large)
            else {
                val bytes = file.readBytes()
                if (bytes.take(4000).any { it == 0.toByte() }) error = context.getString(R.string.binary_file)
                else { val t = String(bytes); original = t; value = TextFieldValue(t) }
            }
        } catch (e: Exception) { error = e.message }
    }
    fun save(root: File) { val v = value ?: return; File(root, path).apply { parentFile?.mkdirs() }.writeText(v.text); original = v.text }
}

object EditorSessions {
    val tabs = mutableStateMapOf<String, SnapshotStateList<OpenTab>>()
    val active = mutableStateMapOf<String, String>()
    fun tabsOf(project: String) = tabs.getOrPut(project) { mutableStateListOf() }
}

private object HlCache {
    private var lastText: String? = null; private var lastExt = ""; private var last: AnnotatedString? = null
    @Synchronized fun get(t: String, ext: String): AnnotatedString {
        if (t == lastText && ext == lastExt && last != null) return last!!
        return Highlighter.highlight(t, ext).also { lastText = t; lastExt = ext; last = it }
    }
}

/** Ghost-text (AI completion) + syntax highlight transformation; the ghost is inserted at [cursor] in grey italics. */
class GhostTransformation(private val ext: String, private val ghost: String, private val cursor: Int, private val highlight: Boolean) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val base = if (highlight) HlCache.get(text.text, ext) else text
        if (ghost.isEmpty() || cursor < 0 || cursor > text.length) return TransformedText(base, OffsetMapping.Identity)
        val out = buildAnnotatedString {
            append(base.subSequence(0, cursor))
            withStyle(SpanStyle(color = Color(0xFF8A8F98), fontStyle = FontStyle.Italic)) { append(ghost) }
            append(base.subSequence(cursor, base.length))
        }
        val g = ghost.length; val c = cursor
        return TransformedText(out, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset <= c) offset else offset + g
            override fun transformedToOriginal(offset: Int) = when { offset <= c -> offset; offset <= c + g -> c; else -> offset - g }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(nav: NavController, project: String, path: String) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val root = remember(project) { app.projects.dir(project) }
    val tabs = EditorSessions.tabsOf(project)
    LaunchedEffect(path) {
        if (path.isNotBlank()) {
            if (tabs.none { it.path == path }) { val t = OpenTab(project, path); tabs.add(t); withContext(Dispatchers.IO) { t.load(root, context) } }
            EditorSessions.active[project] = path
        }
    }
    val activePath = EditorSessions.active[project]
    val tab = tabs.firstOrNull { it.path == activePath } ?: tabs.lastOrNull()
    var confirmLeave by remember { mutableStateOf(false) }
    var showQuickOpen by remember { mutableStateOf(false) }
    var showPalette by remember { mutableStateOf(false) }
    var showGoto by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var inlineEdit by remember { mutableStateOf(false) }
    var closeTab by remember { mutableStateOf<OpenTab?>(null) }
    val vScroll = rememberScrollState()
    val density = LocalDensity.current
    val lineHeightPx = with(density) { 18.sp.toPx() }

    fun open(p: String) {
        if (tabs.none { it.path == p }) { val t = OpenTab(project, p); tabs.add(t); scope.launch(Dispatchers.IO) { t.load(root, context) } }
        EditorSessions.active[project] = p
    }
    fun save(t: OpenTab? = tab) { t ?: return; scope.launch { withContext(Dispatchers.IO) { t.save(root) }; Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show() } }
    fun saveAll() { scope.launch { withContext(Dispatchers.IO) { tabs.filter { it.dirty }.forEach { it.save(root) } }; Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show() } }
    fun scrollToOffset(t: OpenTab, offset: Int) {
        val line = t.value?.text?.substring(0, offset.coerceIn(0, t.value!!.text.length))?.count { it == '\n' } ?: 0
        scope.launch { vScroll.animateScrollTo(((line - 3).coerceAtLeast(0) * lineHeightPx).toInt()) }
    }
    fun doClose(t: OpenTab) {
        val i = tabs.indexOf(t); tabs.remove(t)
        if (EditorSessions.active[project] == t.path) EditorSessions.active[project] = (tabs.getOrNull(i) ?: tabs.getOrNull(i - 1))?.path ?: ""
        if (tabs.isEmpty()) nav.popBackStack()
    }
    fun addSelectionToChat(t: OpenTab) {
        val v = t.value ?: return
        val sel = v.selection
        val text = if (sel.collapsed) v.text else v.text.substring(sel.min, sel.max)
        val l1 = v.text.substring(0, sel.min).count { it == '\n' } + 1
        val l2 = l1 + text.count { it == '\n' }
        app.agent.pendingSelection.value = app.agent.pendingSelection.value + (project to "${t.path}:$l1-$l2\n```${t.ext}\n${text.take(30_000)}\n```")
        scope.launch {
            val c = app.db.chatDao().latestChat(project)
            nav.navigate(Routes.chat(c?.id ?: newChat(project)))
        }
    }
    fun acceptGhost(t: OpenTab) {
        val v = t.value ?: return; val g = t.ghost; if (g.isEmpty()) return
        val c = v.selection.start
        t.change(TextFieldValue(v.text.substring(0, c) + g + v.text.substring(c), TextRange(c + g.length)), forceSnapshot = true)
    }

    // ---- AI autocomplete (debounced)
    val acKey = tab?.value?.let { it.text.hashCode() to it.selection } 
    LaunchedEffect(acKey, settings.autocomplete, tab) {
        val t = tab ?: return@LaunchedEffect
        val v = t.value ?: return@LaunchedEffect
        t.ghost = ""
        if (!settings.autocomplete || !v.selection.collapsed || v.text.length > 400_000) return@LaunchedEffect
        delay(750)
        val c = v.selection.start
        val prefix = v.text.substring(maxOf(0, c - 3000), c)
        val suffix = v.text.substring(c, minOf(v.text.length, c + 1200))
        if (prefix.isBlank()) return@LaunchedEffect
        try {
            val out = app.agent.quick(settings.autocompleteProvider, settings.autocompleteModel,
                "You are a code completion engine. Continue the code at <CURSOR>. Output ONLY the text to insert at the cursor (no explanation, no markdown fences, do not repeat the prefix or the suffix). Keep it short: complete the current statement or at most a few lines. Output nothing if no completion makes sense.",
                "File: ${t.path}\n<PREFIX>${prefix}</PREFIX><CURSOR><SUFFIX>${suffix}</SUFFIX>", maxTokens = 160)
            val g = stripFences(out).trimEnd().lines().take(8).joinToString("\n")
            if (t.value?.text == v.text && t.value?.selection == v.selection && g.isNotBlank() && !suffix.startsWith(g)) t.ghost = g
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    BackHandler(enabled = tabs.any { it.dirty }) { confirmLeave = true }

    Scaffold(topBar = {
        PaTopBar(
            title = { Ltr { Text((if (tab?.dirty == true) "● " else "") + (tab?.name ?: ""), fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            navigationIcon = { BackButton { if (tabs.any { it.dirty }) confirmLeave = true else nav.popBackStack() } },
            actions = {
                IconButton(onClick = { tab?.undo() }, enabled = tab?.canUndo == true) { Text("↶", fontSize = 20.sp) }
                IconButton(onClick = { tab?.redo() }, enabled = tab?.canRedo == true) { Text("↷", fontSize = 20.sp) }
                IconButton(onClick = { showQuickOpen = true }) { Icon(Icons.Default.Search, stringResource(R.string.quick_open)) }
                IconButton(onClick = { save() }, enabled = tab?.dirty == true) { Icon(Icons.Default.Done, stringResource(R.string.save)) }
                IconButton(onClick = { showPalette = true }) { Icon(Icons.Default.Menu, stringResource(R.string.command_palette)) }
            }
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            if (tabs.size > 0) {
                val idx = tabs.indexOf(tab).coerceAtLeast(0)
                ScrollableTabRow(selectedTabIndex = idx, edgePadding = 0.dp) {
                    tabs.forEach { t ->
                        Tab(selected = t == tab, onClick = { EditorSessions.active[project] = t.path }) {
                            Ltr {
                                Row(Modifier.padding(start = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text((if (t.dirty) "● " else "") + t.name, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1)
                                    IconButton(onClick = { if (t.dirty) closeTab = t else doClose(t) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, null, Modifier.size(14.dp)) }
                                }
                            }
                        }
                    }
                }
            }
            val t = tab
            if (t == null) { Text(stringResource(R.string.no_open_files), Modifier.padding(16.dp)); return@Column }
            if (showFind) FindBar(t, onScroll = { scrollToOffset(t, it) }, onClose = { showFind = false })
            val v = t.value
            if (v != null && !v.selection.collapsed && !inlineEdit) Ltr {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = { inlineEdit = true }, label = { Text("✨ " + stringResource(R.string.inline_edit), fontSize = 12.sp) })
                    AssistChip(onClick = { addSelectionToChat(t) }, label = { Text("💬 " + stringResource(R.string.add_to_chat), fontSize = 12.sp) })
                }
            }
            if (t.ghost.isNotEmpty()) Ltr {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("✨ " + t.ghost.lineSequence().first().take(40), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f), maxLines = 1)
                    FilledTonalButton(onClick = { acceptGhost(t) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("⇥ " + stringResource(R.string.accept), fontSize = 12.sp) }
                    IconButton(onClick = { t.ghost = "" }) { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) }
                }
            }
            if (inlineEdit && v != null) InlineEditPanel(t, onClose = { inlineEdit = false })
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    t.error != null -> Text(t.error!!, modifier = Modifier.padding(16.dp))
                    v == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> Ltr {
                        val lineCount = remember(v.text) { v.text.count { it == '\n' } + 1 }
                        val transformation = remember(t.ext, t.ghost, v.selection.start, v.text.length < 150_000) {
                            GhostTransformation(t.ext, t.ghost, v.selection.start, v.text.length < 150_000)
                        }
                        val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                        Row(Modifier.fillMaxSize().verticalScroll(vScroll)) {
                            Text(
                                (1..lineCount).joinToString("\n"),
                                style = style.copy(color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.End),
                                modifier = Modifier.padding(start = 6.dp, end = 8.dp, top = 8.dp).widthIn(min = 28.dp)
                            )
                            Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                                BasicTextField(
                                    value = v, onValueChange = { t.change(it) },
                                    textStyle = style,
                                    visualTransformation = transformation,
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(autoCorrect = false),
                                    modifier = Modifier.padding(top = 8.dp, end = 24.dp, bottom = 200.dp).widthIn(min = 600.dp)
                                        .onPreviewKeyEvent { e ->
                                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            when {
                                                e.key == Key.Tab && t.ghost.isNotEmpty() -> { acceptGhost(t); true }
                                                e.key == Key.Escape && t.ghost.isNotEmpty() -> { t.ghost = ""; true }
                                                e.isCtrlPressed && e.key == Key.S -> { save(t); true }
                                                e.isCtrlPressed && e.key == Key.Z -> { if (e.isShiftPressed) t.redo() else t.undo(); true }
                                                e.isCtrlPressed && e.key == Key.Y -> { t.redo(); true }
                                                e.isCtrlPressed && e.key == Key.P -> { showQuickOpen = true; true }
                                                e.isCtrlPressed && e.key == Key.F -> { showFind = true; true }
                                                e.isCtrlPressed && e.key == Key.G -> { showGoto = true; true }
                                                e.isCtrlPressed && e.key == Key.K -> { inlineEdit = true; true }
                                                e.isCtrlPressed && e.key == Key.L -> { addSelectionToChat(t); true }
                                                e.key == Key.Tab -> { val c = v.selection.start; t.change(TextFieldValue(v.text.substring(0, c) + "    " + v.text.substring(v.selection.end), TextRange(c + 4))); true }
                                                else -> false
                                            }
                                        }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showQuickOpen) QuickOpenDialog(project, onPick = { showQuickOpen = false; open(it) }, onDismiss = { showQuickOpen = false })
    if (showGoto && tab?.value != null) TextInputDialog(stringResource(R.string.go_to_line), stringResource(R.string.line_number), "", stringResource(R.string.go), onConfirm = { s ->
        showGoto = false
        val t = tab; val v = t.value!!
        val n = s.toIntOrNull() ?: return@TextInputDialog
        var off = 0; var line = 1
        while (line < n && off < v.text.length) { val i = v.text.indexOf('\n', off); if (i < 0) break; off = i + 1; line++ }
        t.value = v.copy(selection = TextRange(off))
        scope.launch { vScroll.animateScrollTo(((n - 4).coerceAtLeast(0) * lineHeightPx).toInt()) }
    }, onDismiss = { showGoto = false })
    if (showPalette) {
        val cmds = listOf<Pair<String, () -> Unit>>(
            stringResource(R.string.quick_open) + "  (Ctrl+P)" to { showQuickOpen = true },
            stringResource(R.string.save) + "  (Ctrl+S)" to { save() },
            stringResource(R.string.save_all) to { saveAll() },
            stringResource(R.string.find_replace) + "  (Ctrl+F)" to { showFind = true },
            stringResource(R.string.go_to_line) + "  (Ctrl+G)" to { showGoto = true },
            stringResource(R.string.undo) + "  (Ctrl+Z)" to { tab?.undo(); Unit },
            stringResource(R.string.redo) + "  (Ctrl+Y)" to { tab?.redo(); Unit },
            stringResource(R.string.inline_edit) + "  (Ctrl+K)" to { inlineEdit = true },
            stringResource(R.string.add_to_chat) + "  (Ctrl+L)" to { tab?.let { addSelectionToChat(it) }; Unit },
            (if (settings.autocomplete) stringResource(R.string.autocomplete_off) else stringResource(R.string.autocomplete_on)) to { app.settings.update { it.copy(autocomplete = !it.autocomplete) } },
            stringResource(R.string.close_tab) to { tab?.let { if (it.dirty) closeTab = it else doClose(it) }; Unit },
            stringResource(R.string.reload_from_disk) to { tab?.let { t -> scope.launch(Dispatchers.IO) { t.load(root, context) } }; Unit },
            stringResource(R.string.new_chat) to { scope.launch { nav.navigate(Routes.chat(newChat(project))) }; Unit },
            stringResource(R.string.reindex_codebase) to { scope.launch { try { Toast.makeText(context, app.indexes.reindex(project, root, false), Toast.LENGTH_LONG).show() } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() } }; Unit },
            stringResource(R.string.tab_git) to { nav.navigate(Routes.project(project, 2)) },
            stringResource(R.string.tab_terminal) to { nav.navigate(Routes.project(project, 3)) },
        )
        CommandPaletteDialog(cmds, onDismiss = { showPalette = false })
    }
    closeTab?.let { t ->
        AlertDialog(onDismissRequest = { closeTab = null }, title = { Text(stringResource(R.string.unsaved_changes)) }, text = { Ltr { Text(t.path, fontFamily = FontFamily.Monospace) } },
            confirmButton = { TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { t.save(root) }; doClose(t) }; closeTab = null }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { doClose(t); closeTab = null }) { Text(stringResource(R.string.discard)) } })
    }
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text(stringResource(R.string.unsaved_changes)) },
        confirmButton = { TextButton(onClick = { confirmLeave = false; scope.launch { withContext(Dispatchers.IO) { tabs.filter { it.dirty }.forEach { it.save(root) } }; nav.popBackStack() } }) { Text(stringResource(R.string.save_all)) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false; tabs.filter { it.dirty }.forEach { it.value = TextFieldValue(it.original) }; nav.popBackStack() }) { Text(stringResource(R.string.discard)) } }
    )
}

@Composable
private fun FindBar(t: OpenTab, onScroll: (Int) -> Unit, onClose: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var r by remember { mutableStateOf("") }
    var matchCase by remember { mutableStateOf(false) }
    val v = t.value ?: return
    val count = remember(q, v.text, matchCase) { if (q.isEmpty()) 0 else Regex(Regex.escape(q), if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)).findAll(v.text).count() }
    fun findNext(from: Int, back: Boolean = false) {
        if (q.isEmpty()) return
        val txt = t.value!!.text
        val i = if (back) txt.lastIndexOf(q, (from - 1).coerceAtLeast(0), !matchCase).let { if (it < 0) txt.lastIndexOf(q, txt.length, !matchCase) else it }
                else txt.indexOf(q, from, !matchCase).let { if (it < 0) txt.indexOf(q, 0, !matchCase) else it }
        if (i >= 0) { t.value = t.value!!.copy(selection = TextRange(i, i + q.length)); onScroll(i) }
    }
    Ltr {
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.padding(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text(stringResource(R.string.find)) }, modifier = Modifier.weight(1f), textStyle = TextStyle(fontSize = 13.sp))
                    Text(" $count ", fontSize = 12.sp)
                    TextButton(onClick = { findNext(t.value!!.selection.min, true) }, contentPadding = PaddingValues(4.dp)) { Text("▲") }
                    TextButton(onClick = { findNext(t.value!!.selection.max) }, contentPadding = PaddingValues(4.dp)) { Text("▼") }
                    TextButton(onClick = { matchCase = !matchCase }, contentPadding = PaddingValues(4.dp)) { Text(if (matchCase) "Aa✓" else "Aa") }
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, null) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(r, { r = it }, singleLine = true, placeholder = { Text(stringResource(R.string.replace)) }, modifier = Modifier.weight(1f), textStyle = TextStyle(fontSize = 13.sp))
                    TextButton(enabled = q.isNotEmpty(), onClick = {
                        val cur = t.value!!
                        val sel = cur.text.substring(cur.selection.min, cur.selection.max)
                        if (sel.equals(q, !matchCase)) {
                            t.change(TextFieldValue(cur.text.substring(0, cur.selection.min) + r + cur.text.substring(cur.selection.max), TextRange(cur.selection.min + r.length)), true)
                        }
                        findNext(t.value!!.selection.max)
                    }) { Text(stringResource(R.string.replace)) }
                    TextButton(enabled = q.isNotEmpty(), onClick = {
                        val cur = t.value!!
                        t.change(TextFieldValue(cur.text.replace(q, r, !matchCase), TextRange(0)), true)
                    }) { Text(stringResource(R.string.replace_all)) }
                }
            }
        }
    }
}

/** Cmd+K equivalent: prompt → streamed replacement → diff → accept/reject. */
@Composable
private fun InlineEditPanel(t: OpenTab, onClose: () -> Unit) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf("") }
    var streamed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var preview by remember { mutableStateOf<Pair<FileChange, TextFieldValue>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val start = remember { t.value!!.selection.min }
    val end = remember { t.value!!.selection.max }
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("✨ " + stringResource(R.string.inline_edit) + if (start == end) " · " + stringResource(R.string.insert_at_cursor) else "", style = MaterialTheme.typography.labelLarge)
            if (preview == null) {
                OutlinedTextField(prompt, { prompt = it }, placeholder = { Text(stringResource(R.string.inline_edit_hint)) }, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = prompt.isNotBlank() && !busy, onClick = {
                        busy = true; streamed = ""; err = null
                        job = scope.launch {
                            try {
                                val v = t.value!!
                                val sel = v.text.substring(start, end)
                                val before = v.text.substring(maxOf(0, start - 4000), start)
                                val after = v.text.substring(end, minOf(v.text.length, end + 2000))
                                val out = app.agent.quick(null, null,
                                    "You are an inline code editor. Rewrite the SELECTION according to the INSTRUCTION (or, if the selection is empty, write new code to insert at that point). Output ONLY the replacement code for the selection — no explanations, no markdown fences, no surrounding code. Preserve indentation style.",
                                    "File: ${t.path}\n<BEFORE>${before}</BEFORE>\n<SELECTION>${sel}</SELECTION>\n<AFTER>${after}</AFTER>\nINSTRUCTION: $prompt", 8000) { d -> streamed += d }
                                val repl = stripFences(out).let { if (sel.endsWith("\n") && !it.endsWith("\n")) it + "\n" else it }
                                val newText = v.text.substring(0, start) + repl + v.text.substring(end)
                                preview = FileChange(t.path, "edit", v.text, newText) to TextFieldValue(newText, TextRange(start, start + repl.length))
                            } catch (e: CancellationException) { } catch (e: Exception) { err = e.message }
                            busy = false
                        }
                    }) { Text(stringResource(R.string.generate)) }
                    OutlinedButton(onClick = { job?.cancel(); onClose() }) { Text(stringResource(R.string.cancel)) }
                }
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); if (streamed.isNotEmpty()) CodeBlock(streamed.takeLast(2000)) }
                err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } else {
                DiffCard(preview!!.first, "pending", onAccept = { t.change(preview!!.second, forceSnapshot = true); onClose() }, onReject = { preview = null })
            }
        }
    }
}

@Composable
fun QuickOpenDialog(project: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val app = PocketAgentApp.instance
    var q by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(project) { files = withContext(Dispatchers.IO) { app.projects.listFiles(project) } }
    val results = remember(q, files) {
        files.mapNotNull { p -> Mentions.fuzzyScore(q, p)?.let { p to it } }.sortedByDescending { it.second }.take(60).map { it.first }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.quick_open)) }, text = {
        Column {
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text(stringResource(R.string.quick_open_hint)) }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                results.forEach { p ->
                    Ltr {
                        Column(Modifier.fillMaxWidth().clickable { onPick(p) }.padding(vertical = 6.dp)) {
                            Text(p.substringAfterLast('/'), fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                            Text(p, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } })
}

@Composable
fun CommandPaletteDialog(cmds: List<Pair<String, () -> Unit>>, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(q, cmds) { cmds.mapNotNull { c -> Mentions.fuzzyScore(q, c.first)?.let { c to it } }.sortedByDescending { if (q.isEmpty()) 0 else it.second }.map { it.first } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.command_palette)) }, text = {
        Column {
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("> …") }, modifier = Modifier.fillMaxWidth())
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                shown.forEach { (label, action) ->
                    Text(label, modifier = Modifier.fillMaxWidth().clickable { onDismiss(); action() }.padding(vertical = 10.dp, horizontal = 4.dp))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } })
}
