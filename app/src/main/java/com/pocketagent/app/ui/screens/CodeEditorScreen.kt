package com.pocketagent.app.ui.screens

import android.content.Context
import android.graphics.Typeface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.util.Diagnostic
import com.pocketagent.app.util.EditorLang
import com.pocketagent.app.util.StackFrame
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import kotlinx.coroutines.*
import org.eclipse.tm4e.core.registry.IThemeSource
import java.io.File

/** One open file of the code editor (v1.2, sora-editor). The text lives in the editor; [text] is the last synced copy. */
class CodeTab(val path: String) {
    var text by mutableStateOf<String?>(null)
    var original = ""
    var dirty by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var line = 0
    var column = 0
    val name get() = path.substringAfterLast('/')
    val ext get() = path.substringAfterLast('.', "").lowercase()

    fun load(root: File) {
        val f = File(root, path)
        try {
            if (f.length() > 8_000_000) { error = "File too large (${f.length() / 1_048_576} MB)"; return }
            val bytes = f.readBytes()
            if (bytes.take(8000).any { it == 0.toByte() }) { error = "Binary file"; return }
            val t = String(bytes); original = t; text = t; dirty = false
        } catch (e: Exception) { error = e.message }
    }
}

object CodeSessions {
    val tabs = HashMap<String, SnapshotStateList<CodeTab>>()
    val active = mutableStateMapOf<String, String>()
    fun tabsOf(project: String) = tabs.getOrPut(project) { mutableStateListOf() }
}

/** TextMate grammars + Nocturne themes from assets/textmate, loaded once. */
object Sora {
    @Volatile private var ready: Boolean? = null
    @Synchronized fun init(c: Context): Boolean {
        ready?.let { return it }
        ready = try {
            FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(c.applicationContext.assets))
            GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
            for (name in listOf("nocturne-dark", "nocturne-light")) {
                val path = "textmate/$name.json"
                val src = IThemeSource.fromInputStream(FileProviderRegistry.getInstance().tryGetInputStream(path), path, null)
                ThemeRegistry.getInstance().loadTheme(ThemeModel(src, name).apply { isDark = name.endsWith("dark") })
            }
            true
        } catch (e: Throwable) { com.pocketagent.app.util.AppErrors.log("Sora.init", e); false }
        return ready!!
    }

    fun scheme(dark: Boolean): EditorColorScheme = try {
        if (ready != true) throw IllegalStateException("textmate unavailable")
        ThemeRegistry.getInstance().setTheme(if (dark) "nocturne-dark" else "nocturne-light")
        TextMateColorScheme.create(ThemeRegistry.getInstance())
    } catch (_: Throwable) { if (dark) SchemeDarcula() else EditorColorScheme() }

    fun language(ext: String): io.github.rosemoe.sora.lang.Language = try {
        val scope = EditorLang.scopeFor(ext)
        if (ready != true || scope == null) io.github.rosemoe.sora.lang.EmptyLanguage() else TextMateLanguage.create(scope, true)
    } catch (_: Throwable) { io.github.rosemoe.sora.lang.EmptyLanguage() }
}

/**
 * v1.2 code editor (sora-editor): syntax highlighting for large files, line numbers, pinch zoom, tabs, find/replace,
 * diagnostics squiggles + Problems panel with "Fix with agent", FIM autocomplete, run & debug (stack trace → file:line),
 * and web preview. The previous Compose editor stays available as "Classic editor" (inline AI edit).
 */
@Composable
fun CodeEditorScreen(nav: NavController, project: String, path: String) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val root = remember(project) { app.projects.dir(project) }
    val tabs = CodeSessions.tabsOf(project)
    val dark = LocalGlass.current.dark
    val fa = uiLang() == com.pocketagent.app.util.UiLang.FA
    val soraOk = remember { Sora.init(context) }

    fun open(p: String) {
        if (tabs.none { it.path == p }) { val t = CodeTab(p); tabs.add(t); scope.launch(Dispatchers.IO) { t.load(root) } }
        CodeSessions.active[project] = p
    }
    LaunchedEffect(path) { if (path.isNotBlank()) open(path) }
    val activePath = CodeSessions.active[project]
    val tab = tabs.firstOrNull { it.path == activePath } ?: tabs.lastOrNull()

    var editor by remember { mutableStateOf<CodeEditor?>(null) }
    var shownTab by remember { mutableStateOf<CodeTab?>(null) }
    var editVersion by remember { mutableIntStateOf(0) }
    var showFind by remember { mutableStateOf(false) }
    var showQuickOpen by remember { mutableStateOf(false) }
    var showPalette by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<String?>(null) }   // problems | run
    var confirmLeave by remember { mutableStateOf(false) }
    var closeTab by remember { mutableStateOf<CodeTab?>(null) }
    var suggestion by remember { mutableStateOf("") }
    var runOut by remember { mutableStateOf<Pair<com.pocketagent.app.termux.CmdResult, List<StackFrame>>?>(null) }
    var running by remember { mutableStateOf(false) }
    val problemsMap by app.agent.problems.collectAsStateWithLifecycle()
    val problemsRunning by app.agent.problemsRunning.collectAsStateWithLifecycle()
    val problems = problemsMap[project].orEmpty()

    /** Pulls the editor's text into the active tab (before saving / switching). */
    fun sync() { val e = editor ?: return; val t = shownTab ?: return; t.text = e.text.toString(); t.line = e.cursor.leftLine; t.column = e.cursor.leftColumn }
    fun save(t: CodeTab? = tab) {
        t ?: return
        if (t === shownTab) sync()
        val body = t.text ?: return
        scope.launch {
            withContext(Dispatchers.IO) { File(root, t.path).apply { parentFile?.mkdirs() }.writeText(body) }
            t.original = body; t.dirty = false
            Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show()
        }
    }
    fun doClose(t: CodeTab) {
        val i = tabs.indexOf(t); tabs.remove(t)
        if (shownTab === t) shownTab = null
        if (CodeSessions.active[project] == t.path) CodeSessions.active[project] = (tabs.getOrNull(i) ?: tabs.getOrNull(i - 1))?.path ?: ""
        if (tabs.isEmpty()) nav.popBackStack()
    }
    fun jump(p: String, line: Int, col: Int? = null) {
        val target = if (File(root, p).isFile) p else findByName(root, p.substringAfterLast('/')) ?: return
        open(target)
        scope.launch {
            repeat(40) { if (shownTab?.path == target && editor != null) return@repeat; delay(50) }
            val e = editor ?: return@launch
            val l = (line - 1).coerceIn(0, maxOf(0, e.text.lineCount - 1))
            runCatching { e.setSelection(l, ((col ?: 1) - 1).coerceIn(0, e.text.getColumnCount(l))); e.ensurePositionVisible(l, 0) }
        }
    }
    fun selectionText(): Pair<String, IntRange>? {
        val e = editor ?: return null
        val c = e.cursor
        val text = if (c.isSelected) e.text.subContent(c.leftLine, c.leftColumn, c.rightLine, c.rightColumn).toString() else e.text.toString()
        return text to ((c.leftLine + 1)..(c.rightLine + 1))
    }
    fun addSelectionToChat() {
        val t = tab ?: return
        val (text, lines) = selectionText() ?: return
        app.agent.pendingSelection.value = app.agent.pendingSelection.value + (project to "${t.path}:${lines.first}-${lines.last}\n```${t.ext}\n${text.take(30_000)}\n```")
        scope.launch { val c = app.db.chatDao().latestChat(project); nav.navigate(Routes.chat(c?.id ?: newChat(project))) }
    }
    fun fixWithAgent(list: List<Diagnostic>, extra: String? = null) {
        scope.launch { val id = app.agent.fixWithAgent(project, list, extra, fa); nav.navigate(Routes.chat(id)) }
    }
    fun runFile() {
        val t = tab ?: return
        if (t.dirty) save(t)
        running = true; panel = "run"
        scope.launch {
            runOut = try { app.agent.runForDebug(project, t.path) } catch (e: Exception) { com.pocketagent.app.termux.CmdResult("", "", null, e.message) to emptyList() }
            running = false
            runOut?.second?.firstOrNull()?.let { f -> jump(f.path, f.line) }
        }
    }

    // show the active tab in the editor
    LaunchedEffect(tab, tab?.text != null, editor) {
        val e = editor ?: return@LaunchedEffect
        val t = tab ?: return@LaunchedEffect
        if (shownTab === t) return@LaunchedEffect
        sync()
        val txt = t.text ?: return@LaunchedEffect
        shownTab = t
        e.setEditorLanguage(Sora.language(t.ext))
        e.setText(txt)
        runCatching { e.setSelection(t.line.coerceIn(0, maxOf(0, e.text.lineCount - 1)), 0); e.ensurePositionVisible(t.line, 0) }
        suggestion = ""
    }
    // squiggles for the active file
    LaunchedEffect(problems, shownTab, editVersion == 0) {
        val e = editor ?: return@LaunchedEffect
        val t = shownTab ?: return@LaunchedEffect
        val c = DiagnosticsContainer()
        problems.filter { it.path == t.path || it.path.endsWith("/" + t.path) }.forEachIndexed { i, d ->
            runCatching {
                val l = (d.line - 1).coerceIn(0, e.text.lineCount - 1)
                val cols = e.text.getColumnCount(l)
                val sc = ((d.column ?: 1) - 1).coerceIn(0, cols)
                val start = e.text.getCharIndex(l, sc)
                val end = if (cols > sc) e.text.getCharIndex(l, cols) else start + 1
                val sev = when (d.severity) { Diagnostic.Severity.ERROR -> DiagnosticRegion.SEVERITY_ERROR; Diagnostic.Severity.WARNING -> DiagnosticRegion.SEVERITY_WARNING; else -> DiagnosticRegion.SEVERITY_TYPO }
                c.addDiagnostic(DiagnosticRegion(start, maxOf(end, start + 1), sev, i.toLong(), DiagnosticDetail(d.message, d.source, null, null)))
            }
        }
        e.setDiagnostics(c)
    }
    // FIM autocomplete (debounced on edits)
    LaunchedEffect(editVersion, settings.autocomplete) {
        suggestion = ""
        if (!settings.autocomplete || editVersion == 0) return@LaunchedEffect
        delay(700)
        val e = editor ?: return@LaunchedEffect
        val cur = e.cursor
        if (cur.isSelected) return@LaunchedEffect
        val idx = cur.left
        val all = e.text.toString()
        if (all.length > 400_000) return@LaunchedEffect
        val prefix = all.substring(maxOf(0, idx - 4000), idx.coerceAtMost(all.length))
        val suffix = all.substring(idx.coerceAtMost(all.length), minOf(all.length, idx + 1500))
        if (prefix.isBlank()) return@LaunchedEffect
        val g = try { withContext(Dispatchers.IO) { app.agent.complete(prefix, suffix, shownTab?.path ?: "") } } catch (ce: CancellationException) { throw ce } catch (_: Exception) { "" }
        if (g.isNotBlank() && !suffix.startsWith(g) && e.cursor.left == idx) suggestion = g
    }

    BackHandler(enabled = tabs.any { it.dirty }) { confirmLeave = true }

    Scaffold(topBar = {
        PaTopBar(
            title = { Ltr { Text((if (tab?.dirty == true) "● " else "") + (tab?.name ?: ""), fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            navigationIcon = { BackButton { if (tabs.any { it.dirty }) confirmLeave = true else nav.popBackStack() } },
            actions = {
                IconButton(onClick = { editor?.undo() }) { Text("↶", fontSize = 20.sp) }
                IconButton(onClick = { editor?.redo() }) { Text("↷", fontSize = 20.sp) }
                IconButton(onClick = { showFind = !showFind }) { Icon(Icons.Default.Search, stringResource(R.string.find)) }
                IconButton(onClick = { save() }, enabled = tab?.dirty == true) { Icon(Icons.Default.Done, stringResource(R.string.save)) }
                IconButton(onClick = { showPalette = true }) { Icon(Icons.Default.Menu, stringResource(R.string.command_palette)) }
            })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            if (tabs.isNotEmpty()) {
                val idx = tabs.indexOf(tab).coerceAtLeast(0)
                ScrollableTabRow(selectedTabIndex = idx, edgePadding = 0.dp) {
                    tabs.forEach { t ->
                        Tab(selected = t == tab, onClick = { CodeSessions.active[project] = t.path }) {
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
            val e = editor
            if (showFind && e != null) SoraFindBar(e) { showFind = false; e.searcher.stopSearch() }
            // quick actions row
            Ltr {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = { panel = if (panel == "problems") null else "problems" }, label = {
                        val n = problems.count { it.severity == Diagnostic.Severity.ERROR }
                        Text(stringResource(R.string.problems) + if (problems.isNotEmpty()) " ($n/${problems.size})" else "", fontSize = 12.sp)
                    })
                    if (tab != null && com.pocketagent.app.util.StackTraces.runCommand(tab.path) != null)
                        AssistChip(onClick = { runFile() }, label = { Text("▶ " + stringResource(R.string.run_debug), fontSize = 12.sp) })
                    AssistChip(onClick = { addSelectionToChat() }, label = { Text("💬 " + stringResource(R.string.add_to_chat), fontSize = 12.sp) })
                    AssistChip(onClick = { nav.navigate("preview/" + android.net.Uri.encode(project)) }, label = { Text("🌐 " + stringResource(R.string.preview), fontSize = 12.sp) })
                }
            }
            if (suggestion.isNotEmpty()) Ltr {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("✨ " + suggestion.lineSequence().first().take(50), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f), maxLines = 1, fontFamily = FontFamily.Monospace)
                    FilledTonalButton(onClick = { editor?.commitText(suggestion); suggestion = "" }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("⇥ " + stringResource(R.string.accept), fontSize = 12.sp) }
                    IconButton(onClick = { suggestion = "" }) { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { ctx ->
                    CodeEditor(ctx).apply {
                        setTypefaceText(Typeface.MONOSPACE)
                        setTextSize(13f * settings.fontScale)
                        isLineNumberEnabled = true
                        setPinLineNumber(true)
                        setWordwrap(settings.editorWrap)
                        setTabWidth(4)
                        setColorScheme(Sora.scheme(dark))
                        subscribeEvent(ContentChangeEvent::class.java) { ev, _ ->
                            if (ev.action != ContentChangeEvent.ACTION_SET_NEW_TEXT) { shownTab?.dirty = true; editVersion++ }
                        }
                        editor = this
                    }
                }, modifier = Modifier.fillMaxSize(), onRelease = { it.release() })
                val t = tab
                when {
                    t == null -> Text(stringResource(R.string.no_open_files), Modifier.padding(16.dp))
                    t.error != null -> Text(t.error!!, Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp))
                    t.text == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (!soraOk) Text("TextMate", Modifier.align(Alignment.BottomEnd).padding(4.dp), fontSize = 9.sp, color = MaterialTheme.colorScheme.outline)
            }
            AnimatedVisibility(panel != null) {
                Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    when (panel) {
                        "problems" -> ProblemsPanel(problems, project in problemsRunning, app.agent.diagnosticsCommand(project) != null,
                            onRun = { scope.launch { app.agent.runDiagnostics(project) } },
                            onOpen = { d -> jump(d.path, d.line, d.column) },
                            onFix = { list -> fixWithAgent(list) }, onClose = { panel = null })
                        "run" -> RunPanel(running, runOut, onOpen = { f -> jump(f.path, f.line) }, onFix = {
                            val r = runOut ?: return@RunPanel
                            fixWithAgent(r.second.take(1).map { Diagnostic(it.path, it.line, null, Diagnostic.Severity.ERROR, "crash / exception here", "run") }, (r.first.stdout + "\n" + r.first.stderr + (r.first.error ?: "")).trim())
                        }, onRerun = { runFile() }, onClose = { panel = null })
                    }
                }
            }
        }
    }

    if (showQuickOpen) QuickOpenDialog(project, onPick = { showQuickOpen = false; open(it) }, onDismiss = { showQuickOpen = false })
    if (showPalette) CommandPaletteDialog(listOf(
        stringResource(R.string.quick_open) to { showQuickOpen = true },
        stringResource(R.string.save_all) to { sync(); tabs.filter { it.dirty }.forEach { save(it) } },
        stringResource(R.string.find_replace) to { showFind = true },
        stringResource(R.string.problems) to { panel = "problems" },
        stringResource(R.string.run_diagnostics) to { panel = "problems"; scope.launch { app.agent.runDiagnostics(project) } },
        stringResource(R.string.word_wrap) to { app.settings.update { it.copy(editorWrap = !it.editorWrap) }; editor?.setWordwrap(!settings.editorWrap) },
        (if (settings.autocomplete) stringResource(R.string.autocomplete_off) else stringResource(R.string.autocomplete_on)) to { app.settings.update { it.copy(autocomplete = !it.autocomplete) } },
        stringResource(R.string.classic_editor) to { tab?.let { t -> if (t.dirty) save(t); nav.navigate("editor-classic/" + android.net.Uri.encode(project) + "?path=" + android.net.Uri.encode(t.path)) } },
    ), onDismiss = { showPalette = false })
    closeTab?.let { t ->
        AlertDialog(onDismissRequest = { closeTab = null }, title = { Text(stringResource(R.string.unsaved_changes)) }, text = { Text(t.name) },
            confirmButton = { TextButton(onClick = { save(t); closeTab = null; doClose(t) }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { closeTab = null; doClose(t) }) { Text(stringResource(R.string.discard)) } })
    }
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false }, title = { Text(stringResource(R.string.unsaved_changes)) },
        confirmButton = { TextButton(onClick = { confirmLeave = false; sync(); tabs.filter { it.dirty }.forEach { save(it) }; nav.popBackStack() }) { Text(stringResource(R.string.save_all)) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false; tabs.forEach { it.dirty = false }; nav.popBackStack() }) { Text(stringResource(R.string.discard)) } })
}

private fun findByName(root: File, name: String): String? =
    root.walkTopDown().onEnter { it.name !in setOf(".git", "build", "node_modules", ".gradle") }.firstOrNull { it.isFile && it.name == name }?.relativeTo(root)?.invariantSeparatorsPath

@Composable
private fun SoraFindBar(e: CodeEditor, onClose: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var r by remember { mutableStateOf("") }
    var matchCase by remember { mutableStateOf(false) }
    var regex by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(0) }
    fun search() {
        if (q.isEmpty()) { e.searcher.stopSearch(); count = 0; return }
        runCatching {
            e.searcher.search(q, EditorSearcher.SearchOptions(if (regex) EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION else EditorSearcher.SearchOptions.TYPE_NORMAL, !matchCase))
        }
    }
    LaunchedEffect(q, matchCase, regex) { search(); delay(300); count = runCatching { e.searcher.matchedPositionCount }.getOrDefault(0) }
    Ltr {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("Find", fontSize = 12.sp) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp), textStyle = MaterialTheme.typography.bodySmall)
                Text(" $count ", fontSize = 11.sp)
                IconButton(onClick = { runCatching { e.searcher.gotoPrevious() } }, modifier = Modifier.size(32.dp)) { Text("↑") }
                IconButton(onClick = { runCatching { e.searcher.gotoNext() } }, modifier = Modifier.size(32.dp)) { Text("↓") }
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(r, { r = it }, singleLine = true, placeholder = { Text("Replace", fontSize = 12.sp) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp), textStyle = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { runCatching { if (e.searcher.isMatchedPositionSelected) e.searcher.replaceThis(r) else e.searcher.gotoNext() } }) { Text("1", fontSize = 12.sp) }
                TextButton(onClick = { runCatching { e.searcher.replaceAll(r) } }) { Text("All", fontSize = 12.sp) }
                FilterChip(matchCase, { matchCase = !matchCase }, label = { Text("Aa", fontSize = 11.sp) })
                Spacer(Modifier.width(4.dp))
                FilterChip(regex, { regex = !regex }, label = { Text(".*", fontSize = 11.sp) })
            }
        }
    }
}

@Composable
private fun ProblemsPanel(list: List<Diagnostic>, running: Boolean, hasCommand: Boolean, onRun: () -> Unit, onOpen: (Diagnostic) -> Unit, onFix: (List<Diagnostic>) -> Unit, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.problems), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else TextButton(onClick = onRun, enabled = hasCommand) { Text(stringResource(R.string.run_diagnostics), fontSize = 12.sp) }
            if (list.isNotEmpty()) PillButton(stringResource(R.string.fix_with_agent), { onFix(list) }, style = PillStyle.PRIMARY, small = true)
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) }
        }
        if (list.isEmpty()) Text(stringResource(if (hasCommand) R.string.no_problems else R.string.no_diagnostics_cmd), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(8.dp))
        LazyColumn {
            items(list) { d ->
                Ltr {
                    Row(Modifier.fillMaxWidth().clickable { onOpen(d) }.padding(vertical = 5.dp, horizontal = 4.dp), verticalAlignment = Alignment.Top) {
                        Text(when (d.severity) { Diagnostic.Severity.ERROR -> "●"; Diagnostic.Severity.WARNING -> "▲"; else -> "ℹ" },
                            color = when (d.severity) { Diagnostic.Severity.ERROR -> cs.error; Diagnostic.Severity.WARNING -> Color(0xFFE0A030); else -> cs.primary }, fontSize = 12.sp)
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.message, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text("${d.path}:${d.line}" + (d.column?.let { ":$it" } ?: ""), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = cs.outline, maxLines = 1)
                        }
                        TextButton(onClick = { onFix(listOf(d)) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("✨", fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunPanel(running: Boolean, out: Pair<com.pocketagent.app.termux.CmdResult, List<StackFrame>>?, onOpen: (StackFrame) -> Unit, onFix: () -> Unit, onRerun: () -> Unit, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.run_debug), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else {
                out?.first?.let { r -> Text(if (r.ok) "✓ exit 0" else "✗ " + (r.exitCode?.let { "exit $it" } ?: ""), color = if (r.ok) Color(0xFF3DDC97) else cs.error, fontSize = 12.sp) }
                TextButton(onClick = onRerun) { Text("▶", fontSize = 12.sp) }
            }
            if (out != null && !out.first.ok) PillButton(stringResource(R.string.fix_with_agent), onFix, style = PillStyle.PRIMARY, small = true)
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) }
        }
        if (out != null) Ltr {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                out.second.forEach { f ->
                    Text("↳ ${f.path}:${f.line}" + (f.function?.let { "  ($it)" } ?: ""), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = cs.primary,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { onOpen(f) }.padding(vertical = 3.dp))
                }
                val text = (out.first.stdout + (if (out.first.stderr.isNotEmpty()) "\n" + out.first.stderr else "") + (out.first.error?.let { "\n$it" } ?: "")).trim()
                Text(text.takeLast(12_000).ifEmpty { "(no output)" }, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
            }
        }
    }
}
