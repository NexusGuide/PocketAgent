package com.pocketagent.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.Rules
import com.pocketagent.app.agent.Skill
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.launch
import java.io.File

// ============================================================ Skills

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillsScreen(nav: NavController, project: String?) {
    val app = PocketAgentApp.instance
    val root = project?.let { app.projects.dir(it) }
    var version by remember { mutableIntStateOf(0) }
    val skills = remember(version) { app.agent.skills.list(root) }
    val agents = remember(version, root) { com.pocketagent.app.agent.CustomAgents.load(root) }
    var editing by remember { mutableStateOf<Skill?>(null) }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.skills) + (project?.let { " · $it" } ?: "")) }, navigationIcon = { BackButton { nav.popBackStack() } }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { editing = Skill("", "", "# Steps\n1. ", if (root != null) "project" else "app") }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.new_skill)) }) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.skills_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(skills, key = { it.source + it.name }) { s ->
                Card(onClick = { editing = s }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Ltr { Text(s.name, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f)) }
                            if (s.author == com.pocketagent.app.agent.SkillWrites.AUTHOR) AssistChip(onClick = { editing = s }, label = { Text(stringResource(R.string.skill_by_agent), fontSize = 11.sp) },
                                modifier = Modifier.padding(end = 6.dp))
                            AssistChip(onClick = {}, label = { Text(sourceLabel(s.source), fontSize = 11.sp) })
                        }
                        Text(s.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            // v1.4 batch 3: the project's custom sub-agents (.cursor/agents, .pocketagent/agents)
            item {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.custom_agents), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(if (root == null) R.string.custom_agents_open_project else R.string.custom_agents_desc), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (root != null && agents.isEmpty()) item { Text(stringResource(R.string.custom_agents_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
            items(agents, key = { "agent:" + it.name }) { a ->
                Card(onClick = { project?.let { p -> nav.navigate(Routes.editor(p, a.source)) } }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Ltr { Text(a.name, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f)) }
                            if (a.readonly) AssistChip(onClick = {}, label = { Text(stringResource(R.string.agent_readonly), fontSize = 11.sp) }, modifier = Modifier.padding(end = 6.dp))
                            AssistChip(onClick = {}, label = { Ltr { Text(a.model ?: stringResource(R.string.agent_model_inherit), fontSize = 11.sp, maxLines = 1) } })
                        }
                        Text(a.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Ltr { Text(a.source + (a.tools?.let { " · tools: " + it.joinToString(", ") } ?: ""), fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
    editing?.let { s ->
        var name by remember(s) { mutableStateOf(s.name) }
        var desc by remember(s) { mutableStateOf(s.description) }
        var body by remember(s) { mutableStateOf(s.body) }
        var scopeProject by remember(s) { mutableStateOf(s.source == "project" || (s.source == "builtin" && root != null)) }
        val builtin = s.source == "builtin"
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (s.name.isBlank()) stringResource(R.string.new_skill) else s.name) }, text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (builtin) Text(stringResource(R.string.builtin_skill_hint), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(desc, { desc = it }, label = { Text(stringResource(R.string.description)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(body, { body = it }, label = { Text(stringResource(R.string.instructions_md)) }, minLines = 8, modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Content))
                if (root != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(scopeProject, { scopeProject = it }); Text(stringResource(R.string.save_in_project))
                }
                if (!builtin && s.file != null) TextButton(onClick = { app.agent.skills.delete(s); editing = null; version++ }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                if (s.file != null && s.name != name) s.file.delete()
                app.agent.skills.save(name, desc, body, if (scopeProject) root else null, author = s.author)
                editing = null; version++
            }) { Text(stringResource(R.string.save)) }
        }, dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
private fun sourceLabel(s: String) = when (s) { "builtin" -> stringResource(R.string.builtin); "project" -> stringResource(R.string.project); else -> stringResource(R.string.app_wide) }

// ============================================================ Memory

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(nav: NavController, project: String?) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val root = project?.let { app.projects.dir(it) }
    var scope by remember { mutableStateOf(if (root != null) "project" else "global") }
    var text by remember(scope) { mutableStateOf(app.agent.memory.read(scope, root)) }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.memory)) }, navigationIcon = { BackButton { nav.popBackStack() } },
        actions = { IconButton(onClick = { app.agent.memory.write(scope, root, text, false); Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show() }) { Icon(Icons.Default.Done, stringResource(R.string.save)) } }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row {
                if (root != null) FilterChip(scope == "project", { scope = "project" }, label = { Text(stringResource(R.string.project) + " · " + project) }, modifier = Modifier.padding(end = 6.dp))
                FilterChip(scope == "global", { scope = "global" }, label = { Text(stringResource(R.string.global)) })
            }
            Text(stringResource(R.string.memory_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxSize(), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Content),
                placeholder = { Text("- Build with `sh ./gradlew assembleDebug`\n- User prefers Kotlin coroutines…") })
        }
    }
}

// ============================================================ Rules

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(nav: NavController, project: String?) {
    val app = PocketAgentApp.instance
    val s by app.settings.state.collectAsStateWithLifecycle()
    val root = project?.let { app.projects.dir(it) }
    var version by remember { mutableIntStateOf(0) }
    val rules = remember(version, root) { root?.let { Rules.loadProjectRules(it) } ?: emptyList() }
    var global by remember { mutableStateOf(s.globalRules) }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.rules)) }, navigationIcon = { BackButton { app.settings.update { it.copy(globalRules = global) }; nav.popBackStack() } }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.global_rules), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.global_rules_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(global, { global = it; app.settings.update { st -> st.copy(globalRules = it) } }, minLines = 4, modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content), placeholder = { Text("Always write tests. Prefer small functions…") })
            if (root != null) {
                HorizontalDivider()
                Text(stringResource(R.string.project_rules), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.project_rules_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                rules.forEach { r ->
                    Card(onClick = { nav.navigate(Routes.editor(project, r.path)) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Ltr { Text(r.path, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
                            Text((if (r.alwaysApply) "alwaysApply" else if (r.globs.isNotEmpty()) "globs: " + r.globs.joinToString() else "agent-requested") +
                                (r.description.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val dir = File(root, ".cursor/rules").apply { mkdirs() }
                        var f = File(dir, "new-rule.mdc"); var i = 2
                        while (f.exists()) { f = File(dir, "new-rule-$i.mdc"); i++ }
                        f.writeText("---\ndescription: What this rule is about\nglobs: src/**/*.kt\nalwaysApply: false\n---\n\n- Rule text here\n")
                        version++
                        nav.navigate(Routes.editor(project, f.relativeTo(root).invariantSeparatorsPath))
                    }) { Text("+ .mdc") }
                    OutlinedButton(onClick = {
                        val f = File(root, "AGENTS.md"); if (!f.exists()) f.writeText("# Agent instructions\n\n- \n")
                        version++; nav.navigate(Routes.editor(project, "AGENTS.md"))
                    }) { Text("AGENTS.md") }
                    OutlinedButton(onClick = {
                        val f = File(root, ".cursorrules"); if (!f.exists()) f.writeText("")
                        version++; nav.navigate(Routes.editor(project, ".cursorrules"))
                    }) { Text(".cursorrules") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ============================================================ Secrets

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretsScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val secrets by app.secure.secrets.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.secrets)) }, navigationIcon = { BackButton { nav.popBackStack() } }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.add_secret)) }) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.secrets_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(secrets.keys.sorted()) { k ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ltr { Text("{{secret:$k}}", fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f)) }
                        Text("••••", color = MaterialTheme.colorScheme.outline)
                        IconButton(onClick = { app.secure.setSecret(k, null) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
    if (adding) {
        var name by remember { mutableStateOf("") }
        var value by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { adding = false }, title = { Text(stringResource(R.string.add_secret)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it.filter { c -> c.isLetterOrDigit() || c in "_.-" } }, label = { Text(stringResource(R.string.name)) }, singleLine = true)
                OutlinedTextField(value, { value = it }, label = { Text(stringResource(R.string.value)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text(stringResource(R.string.stored_encrypted), style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { TextButton(enabled = name.isNotBlank() && value.isNotEmpty(), onClick = { app.secure.setSecret(name, value); adding = false }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

// ============================================================ Crash logs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrashLogsScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val files = remember(version) { app.crashDir.listFiles()?.sortedByDescending { it.name } ?: emptyList() }
    var open by remember { mutableStateOf<File?>(null) }
    fun share(f: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Pocket Agent crash ${f.name}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.name))
    }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.crash_logs)) }, navigationIcon = { BackButton { nav.popBackStack() } },
        actions = { TextButton(enabled = files.isNotEmpty(), onClick = { files.forEach { it.delete() }; version++ }) { Text(stringResource(R.string.clear)) } }) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (files.isEmpty()) item { Text(stringResource(R.string.no_crashes)) }
            items(files, key = { it.name }) { f ->
                Card(onClick = { open = f }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Ltr { Text(f.name, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
                            Text(remember(f) { f.readLines().drop(5).firstOrNull { it.isNotBlank() } ?: "" }, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { share(f) }) { Icon(Icons.Default.Share, stringResource(R.string.share)) }
                    }
                }
            }
        }
    }
    open?.let { f -> FullDialog(f.name, { open = null }, actions = { TextButton(onClick = { share(f) }) { Text(stringResource(R.string.share)) } }) {
        Column(Modifier.verticalScroll(rememberScrollState())) { CodeBlock(f.readText(), maxChars = 100_000) }
    } }
}

// ============================================================ Background tasks

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(nav: NavController) {
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = { PaTopBar(title = { Text(stringResource(R.string.background_tasks)) }, navigationIcon = { BackButton { nav.popBackStack() } }) }) { pad ->
        Box(Modifier.padding(pad)) { TasksList(nav) }
    }
}

@Composable
fun TasksList(nav: NavController) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val tasks by app.db.chatDao().backgroundChats().collectAsStateWithLifecycle(emptyList())
    val running by app.agent.running.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text(stringResource(R.string.background_task_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (tasks.isEmpty()) item { EmptyState("⏱", stringResource(R.string.no_tasks), stringResource(R.string.empty_tasks_body)) }
        items(tasks, key = { it.id }) { c ->
            GlassCard(Modifier.fillMaxWidth(), radius = 20.dp, onClick = { nav.navigate(Routes.chat(c.id)) }) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(taskStateIcon(c.taskState) + " ", fontSize = 18.sp)
                    Column(Modifier.weight(1f)) {
                        Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Ltr { Text(c.projectName + " · " + (c.taskState ?: ""), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    if (c.id in running) PillButton(stringResource(R.string.stop), { app.agent.stop(c.id) }, small = true, style = PillStyle.DANGER)
                    else if (c.taskState == "queued") PillButton(stringResource(R.string.cancel), { scope.launch { app.db.chatDao().setTaskState(c.id, "stopped") } }, small = true)
                }
            }
        }
    }
}
