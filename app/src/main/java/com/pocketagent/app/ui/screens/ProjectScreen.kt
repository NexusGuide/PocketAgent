package com.pocketagent.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.data.ChatEntity
import com.pocketagent.app.git.GhIssue
import com.pocketagent.app.git.GitHubApi
import com.pocketagent.app.git.GitService
import com.pocketagent.app.git.GitStatusInfo
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectScreen(nav: NavController, name: String, initialTab: Int = 0) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    var menu by remember { mutableStateOf(false) }
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val idxStatus by app.indexes.status.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        GlassHeader(name, onBack = { nav.popBackStack() }, subtitle = app.projects.termuxPath(name)) {
            IconButton(onClick = { nav.navigate(Routes.editor(name, "")) }) { Icon(Icons.Default.Edit, stringResource(R.string.editor)) }
            IconButton(onClick = { nav.navigate("preview/" + android.net.Uri.encode(name)) }) { Icon(painterResource(R.drawable.ic_line_globe), stringResource(R.string.preview)) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.skills)) }, onClick = { menu = false; nav.navigate("skills?project=" + android.net.Uri.encode(name)) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.memory)) }, onClick = { menu = false; nav.navigate("memory?project=" + android.net.Uri.encode(name)) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.rules)) }, onClick = { menu = false; nav.navigate("rules?project=" + android.net.Uri.encode(name)) })
                    DropdownMenuItem(text = { Column { Text(stringResource(R.string.reindex_codebase)); Text(idxStatus[name] ?: "", style = MaterialTheme.typography.labelSmall) } }, onClick = {
                        menu = false
                        scope.launch { try { Toast.makeText(context, app.indexes.reindex(name, app.projects.dir(name), true), Toast.LENGTH_LONG).show() } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() } }
                    })
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(bottom = 6.dp), contentAlignment = Alignment.Center) {
            PillNav(listOf(stringResource(R.string.tab_chats), stringResource(R.string.tab_files), stringResource(R.string.tab_git), stringResource(R.string.tab_terminal)), tab, { tab = it })
        }
        androidx.compose.animation.AnimatedContent(tab, label = "ptab", modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)) }) { t ->
            Box(Modifier.fillMaxSize()) {
                when (t) {
                    0 -> ChatsTab(nav, name)
                    1 -> FilesTab(nav, name)
                    2 -> SourceControlTab(nav, name)
                    else -> TerminalTab(nav, name)
                }
            }
        }
    }
}

/** Creates a new chat (optionally sending a first prompt) and opens it. */
suspend fun newChat(project: String, mode: String = "agent", prompt: String? = null): Long {
    val app = PocketAgentApp.instance
    val p = app.secure.providers.value.firstOrNull()
    val id = app.db.chatDao().insertChat(ChatEntity(projectName = project, title = "", providerId = p?.id, model = p?.model, mode = mode, effort = app.settings.lastEffort.key))
    if (prompt != null) app.agent.send(id, prompt)
    return id
}

@Composable
private fun ChatsTab(nav: NavController, project: String) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allChats by app.db.chatDao().chatsFor(project).collectAsStateWithLifecycle(emptyList())
    val running by app.agent.running.collectAsStateWithLifecycle()
    // v1.4 batch 2: search box — chat titles (LIKE) + message text (FTS4 session search), with the best snippet per chat
    var query by rememberSaveable { mutableStateOf("") }
    val match = remember(query) { com.pocketagent.app.agent.SessionSearch.ftsQuery(query) }
    val found by remember(query, match) {
        when {
            query.isBlank() -> kotlinx.coroutines.flow.flowOf(null)
            match == null -> app.db.chatDao().searchChats(project, com.pocketagent.app.data.AppDatabase.likePattern(query.trim()))
            else -> app.db.chatDao().searchChatsFts(project, com.pocketagent.app.data.AppDatabase.likePattern(query.trim()), match)
        }
    }.collectAsStateWithLifecycle(null)
    val hits by remember(match) { if (match == null) kotlinx.coroutines.flow.flowOf(emptyList()) else app.db.chatDao().searchSessionsFlow(match, project, -1L, 200) }
        .collectAsStateWithLifecycle(emptyList())
    val snippetOf = remember(hits) { hits.groupBy { it.chatId }.mapValues { it.value.first().snippet } }
    val chats = found ?: allChats
    var toDelete by remember { mutableStateOf<ChatEntity?>(null) }
    var toRename by remember { mutableStateOf<ChatEntity?>(null) }
    var bgTask by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (allChats.size > 1 || query.isNotEmpty()) item(key = "search") {
                SearchPill(query, { query = it }, stringResource(R.string.search_chats_project), Modifier.fillMaxWidth().padding(bottom = 4.dp))
            }
            if (found != null && chats.isEmpty()) item(key = "none") {
                Text(stringResource(R.string.no_results), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(14.dp))
            }
            if (allChats.isEmpty()) item { EmptyState("🤖", stringResource(R.string.no_chats), stringResource(R.string.empty_agent_body)) }
            items(chats, key = { it.id }) { c ->
                GlassCard(Modifier.fillMaxWidth(), radius = 20.dp, onClick = { nav.navigate(Routes.chat(c.id)) }) {
                    Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.title.ifBlank { stringResource(R.string.new_chat) }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Text(
                                (if (c.id in running) "● " + stringResource(R.string.running) + "  " else "") +
                                    modeLabel(c.mode) + " · " + (c.model ?: "") + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.updatedAt)),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
                            )
                            snippetOf[c.id]?.takeIf { query.isNotBlank() }?.let { sn -> SnippetText(sn, Modifier.padding(top = 3.dp)) }
                        }
                        if (c.background) Text(taskStateIcon(c.taskState), modifier = Modifier.padding(horizontal = 4.dp))
                        IconButton(onClick = { toRename = c }) { Icon(Icons.Default.Edit, stringResource(R.string.rename_chat)) }
                        IconButton(onClick = { toDelete = c }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("⏱ " + stringResource(R.string.background_task), { bgTask = true }, small = true)
            PillButton(stringResource(R.string.new_agent_session), { scope.launch { nav.navigate(Routes.chat(newChat(project))) } }, style = PillStyle.PRIMARY, icon = Icons.Default.Add)
        }
    }
    toRename?.let { c ->
        TextInputDialog(stringResource(R.string.rename_chat), stringResource(R.string.name), c.title, stringResource(R.string.save),
            onConfirm = { t -> scope.launch { app.db.chatDao().rename(c.id, t) }; toRename = null }, onDismiss = { toRename = null })
    }
    if (bgTask) {
        var prompt by remember { mutableStateOf("") }
        var mode by remember { mutableStateOf("agent") }
        AlertDialog(onDismissRequest = { bgTask = false }, title = { Text(stringResource(R.string.background_task)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.background_task_desc), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(prompt, { prompt = it }, minLines = 3, modifier = Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.input_hint_mentions)) })
                Row { listOf("ask", "plan", "agent").forEach { m -> FilterChip(mode == m, { mode = m }, label = { Text(modeLabel(m)) }, modifier = Modifier.padding(end = 6.dp)) } }
            }
        }, confirmButton = { TextButton(enabled = prompt.isNotBlank(), onClick = {
            val p = prompt; bgTask = false
            scope.launch { app.agent.enqueueBackground(project, p, mode); Toast.makeText(context, R.string.task_queued, Toast.LENGTH_SHORT).show() }
        }) { Text(stringResource(R.string.queue_task)) } }, dismissButton = { TextButton(onClick = { bgTask = false }) { Text(stringResource(R.string.cancel)) } })
    }
    toDelete?.let { c ->
        ConfirmDialog(stringResource(R.string.delete_chat), c.title.ifBlank { stringResource(R.string.new_chat) }, stringResource(R.string.delete),
            onConfirm = { app.agent.stop(c.id); scope.launch { app.db.chatDao().deleteChat(c.id); app.agent.checkpoints.deleteChat(c.id); app.agent.todos.delete(c.id); app.agent.plans.delete(c.id) }; toDelete = null }, onDismiss = { toDelete = null })
    }
}

@Composable
fun modeLabel(mode: String) = when (mode) {
    "ask" -> stringResource(R.string.mode_ask); "plan" -> stringResource(R.string.mode_plan); else -> stringResource(R.string.mode_agent)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilesTab(nav: NavController, project: String) {
    val app = PocketAgentApp.instance
    val root = remember(project) { app.projects.dir(project) }
    var expanded by rememberSaveable { mutableStateOf(setOf<String>()) }
    var version by remember { mutableIntStateOf(0) }
    var newItem by remember { mutableStateOf<Pair<Boolean, String>?>(null) } // (isDir, parentRel)
    var actionFor by remember { mutableStateOf<File?>(null) }
    val context = LocalContext.current

    val rows = remember(expanded, version) {
        val out = mutableListOf<Pair<File, Int>>()
        fun walk(d: File, depth: Int) {
            d.listFiles()?.filter { it.name != ".git" }?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach { f ->
                out.add(f to depth)
                if (f.isDirectory && f.relativeTo(root).path in expanded) walk(f, depth + 1)
            }
        }
        walk(root, 0); out
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { newItem = false to "" }) { Text("+ " + stringResource(R.string.new_file)) }
            TextButton(onClick = { newItem = true to "" }) { Text("+ " + stringResource(R.string.new_folder)) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { version++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        }
        HorizontalDivider()
        if (rows.isEmpty()) Text(stringResource(R.string.empty_project), modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Ltr {
            LazyColumn(Modifier.fillMaxSize()) {
                items(rows, key = { it.first.path }) { (f, depth) ->
                    val rel = f.relativeTo(root).invariantSeparatorsPath
                    Row(
                        Modifier.fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (f.isDirectory) expanded = if (rel in expanded) expanded - rel else expanded + rel
                                    else nav.navigate(Routes.editor(project, rel))
                                },
                                onLongClick = { actionFor = f }
                            )
                            .padding(start = (12 + depth * 16).dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(if (f.isDirectory) (if (rel in expanded) "▾ 📂" else "▸ 📁") else "   📄", fontSize = 14.sp)
                        Spacer(Modifier.width(6.dp))
                        Text(f.name, fontFamily = FontFamily.Monospace, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    newItem?.let { (isDir, parent) ->
        TextInputDialog(stringResource(if (isDir) R.string.new_folder else R.string.new_file), stringResource(R.string.path_hint), parent, stringResource(R.string.create),
            onConfirm = { p ->
                val f = File(root, p).canonicalFile
                if (com.pocketagent.app.util.PathSafety.isInside(f, root, allowRoot = false)) {
                    if (isDir) f.mkdirs() else { f.parentFile?.mkdirs(); if (!f.exists()) f.writeText("") }
                    version++
                    if (!isDir) nav.navigate(Routes.editor(project, f.relativeTo(root.canonicalFile).invariantSeparatorsPath))
                }
                newItem = null
            }, onDismiss = { newItem = null })
    }
    actionFor?.let { f ->
        val rel = f.relativeTo(root).invariantSeparatorsPath
        var renaming by remember { mutableStateOf(false) }
        if (!renaming) AlertDialog(
            onDismissRequest = { actionFor = null },
            title = { Ltr { Text(rel, fontFamily = FontFamily.Monospace) } },
            text = {
                Column {
                    if (f.isDirectory) {
                        TextButton(onClick = { newItem = false to "$rel/"; actionFor = null }) { Text(stringResource(R.string.new_file)) }
                        TextButton(onClick = { newItem = true to "$rel/"; actionFor = null }) { Text(stringResource(R.string.new_folder)) }
                    }
                    TextButton(onClick = { renaming = true }) { Text(stringResource(R.string.rename)) }
                    TextButton(onClick = { f.deleteRecursively(); version++; actionFor = null }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { actionFor = null }) { Text(stringResource(R.string.close)) } }
        ) else TextInputDialog(stringResource(R.string.rename), stringResource(R.string.path_hint), rel, stringResource(R.string.save),
            onConfirm = { p ->
                val dest = File(root, p).canonicalFile
                if (com.pocketagent.app.util.PathSafety.isInside(dest, root, allowRoot = false) && !dest.exists()) { dest.parentFile?.mkdirs(); f.renameTo(dest) }
                else Toast.makeText(context, R.string.invalid_name, Toast.LENGTH_SHORT).show()
                version++; actionFor = null
            }, onDismiss = { actionFor = null })
    }
}

fun taskStateIcon(s: String?) = when (s) { "queued" -> "⏳"; "running" -> "●"; "done" -> "✅"; "failed" -> "⚠"; "stopped" -> "⏹"; else -> "" }

/** v1.4 batch 2: a session-search snippet with the matched words («…») highlighted. */
@Composable
fun SnippetText(snippet: String, modifier: Modifier = Modifier) {
    val (text, ranges) = remember(snippet) { com.pocketagent.app.agent.SessionSearch.highlightRanges(snippet.replace('\n', ' ')) }
    val accent = MaterialTheme.colorScheme.primary
    val annotated = remember(text, ranges, accent) {
        androidx.compose.ui.text.buildAnnotatedString {
            append(text)
            ranges.forEach { r -> addStyle(androidx.compose.ui.text.SpanStyle(color = accent, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), r.first, r.last + 1) }
        }
    }
    Text(annotated, style = MaterialTheme.typography.bodySmall.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content),
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier)
}
