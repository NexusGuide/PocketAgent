package com.pocketagent.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.github.difflib.DiffUtils
import com.github.difflib.UnifiedDiffUtils
import com.github.difflib.text.DiffRow
import com.github.difflib.text.DiffRowGenerator
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.git.*
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.theme.CodeColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun SourceControlTab(nav: NavController, project: String) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dir = remember(project) { app.projects.dir(project) }
    val accounts by app.secure.githubAccounts.collectAsStateWithLifecycle()
    val defaultLogin by app.secure.githubDefault.collectAsStateWithLifecycle()
    val projSettings by remember(project) { app.db.chatDao().projectSettingsFlow(project) }.collectAsStateWithLifecycle(null)
    val account = GitHubAccounts.resolve(accounts, defaultLogin, projSettings?.githubAccount)
    val token = account?.token
    var accountMenu by remember { mutableStateOf(false) }
    var isRepo by remember { mutableStateOf(GitService.isRepo(dir)) }
    var files by remember { mutableStateOf<List<ChangedFile>>(emptyList()) }
    var branches by remember { mutableStateOf<GitService.Branches?>(null) }
    var origin by remember { mutableStateOf<String?>(null) }
    var commits by remember { mutableStateOf<List<CommitInfo>>(emptyList()) }
    var issues by remember { mutableStateOf<List<GhIssue>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var output by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var branchMenu by remember { mutableStateOf(false) }
    var newBranch by remember { mutableStateOf(false) }
    var confirmPush by remember { mutableStateOf(false) }
    var prDialog by remember { mutableStateOf(false) }
    var openIssue by remember { mutableStateOf<GhIssue?>(null) }
    var diffFor by remember { mutableStateOf<Pair<ChangedFile, Boolean>?>(null) } // (file, staged)
    var commitShown by remember { mutableStateOf<CommitInfo?>(null) }
    var genBusy by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    val gh = GitService.parseGithub(origin)

    fun run(block: suspend () -> String?) {
        scope.launch {
            busy = true
            output = try { block() } catch (e: Exception) { "⚠ " + (e.message ?: e.javaClass.simpleName) }
            busy = false; version++
        }
    }
    LaunchedEffect(version, isRepo) {
        if (!isRepo) return@LaunchedEffect
        try {
            files = GitService.changedFiles(dir); branches = GitService.branchInfo(dir); origin = GitService.originUrl(dir); commits = GitService.commits(dir, 60)
        } catch (e: Exception) { output = e.message }
    }

    if (!isRepo) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.not_a_repo))
            Spacer(Modifier.height(8.dp))
            Button(onClick = { scope.launch { GitService.init(dir); isRepo = true } }) { Text(stringResource(R.string.init_git)) }
        }
        return
    }
    val staged = files.filter { it.staged != null }
    val unstaged = files.filter { it.unstaged != null }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        // branch row
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { branchMenu = true }, modifier = Modifier.fillMaxWidth()) { Ltr { Text("⎇ " + (branches?.current ?: "…"), maxLines = 1, overflow = TextOverflow.Ellipsis) } }
                DropdownMenu(branchMenu, { branchMenu = false }) {
                    DropdownMenuItem(text = { Text("+ " + stringResource(R.string.new_branch)) }, onClick = { branchMenu = false; newBranch = true })
                    branches?.local?.forEach { b -> DropdownMenuItem(text = { Ltr { Text((if (b == branches?.current) "✓ " else "   ") + b, fontFamily = FontFamily.Monospace) } }, onClick = {
                        branchMenu = false; run { GitService.switchBranch(dir, b); "⎇ $b" } }) }
                    branches?.remote?.filter { r -> branches?.local?.contains(r.substringAfter('/')) != true }?.forEach { b ->
                        DropdownMenuItem(text = { Ltr { Text("☁ $b", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.outline) } }, onClick = {
                            branchMenu = false; run { GitService.switchBranch(dir, b); "⎇ $b" } })
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            TextButton(enabled = !busy && origin != null, onClick = { run { GitService.fetch(dir, token) } }) { Text(stringResource(R.string.fetch)) }
            TextButton(enabled = !busy && origin != null, onClick = { run { GitService.pull(dir, token) } }) { Text(stringResource(R.string.pull)) }
            TextButton(enabled = !busy && origin != null, onClick = { confirmPush = true }) { Text(stringResource(R.string.push)) }
        }
        origin?.let { Ltr { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        // per-project GitHub account (clone/push/pull/API)
        Box {
            SettingRow(stringResource(R.string.gh_project_account),
                value = when {
                    accounts.isEmpty() -> stringResource(R.string.gh_not_connected)
                    projSettings?.githubAccount == null || accounts.none { it.login.equals(projSettings?.githubAccount, true) } -> stringResource(R.string.gh_use_default, "@" + (account?.login ?: "?"))
                    else -> "@" + account!!.login
                },
                painter = androidx.compose.ui.res.painterResource(R.drawable.ic_brand_github), brand = true,
                onClick = { if (accounts.isEmpty()) nav.navigate("github") else accountMenu = true })
            DropdownMenu(accountMenu, { accountMenu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.gh_use_default, "@" + (app.secure.defaultAccount()?.login ?: "?"))) }, onClick = {
                    accountMenu = false; scope.launch { app.agent.setProjectGithubAccount(project, null) } })
                accounts.forEach { a -> DropdownMenuItem(text = { Text((if (a.login.equals(projSettings?.githubAccount, true)) "✓ " else "   ") + "@" + a.login) }, onClick = {
                    accountMenu = false; scope.launch { app.agent.setProjectGithubAccount(project, a.login) } }) }
                DropdownMenuItem(text = { Text("+ " + stringResource(R.string.gh_add_account)) }, onClick = { accountMenu = false; nav.navigate("github") })
            }
        }

        // commit box
        OutlinedTextField(msg, { msg = it }, label = { Text(stringResource(R.string.commit_message)) }, modifier = Modifier.fillMaxWidth(), minLines = 2,
            trailingIcon = {
                if (genBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else TextButton(enabled = files.isNotEmpty(), onClick = {
                    genBusy = true
                    scope.launch {
                        try {
                            val d = GitService.diff(dir, true).ifBlank { GitService.diff(dir, false) }
                            val untracked = files.filter { it.unstaged == "U" }.joinToString("\n") { "new file: ${it.path}" }
                            msg = app.agent.quick(null, null,
                                "Write a git commit message for the diff: a concise imperative subject line (≤ 72 chars, conventional-commit prefix if the repo uses them), a blank line, then 1–5 short bullet points if useful. Output only the message.",
                                (d + "\n" + untracked).take(30_000), 400).trim().removePrefix("```").removeSuffix("```").trim()
                        } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
                        genBusy = false
                    }
                }) { Text("✨") }
            })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = msg.isNotBlank() && !busy && files.isNotEmpty(), onClick = {
                run {
                    if (staged.isEmpty()) GitService.stageAll(dir)
                    val (n, e) = app.agent.authorFor(project)
                    GitService.commit(dir, msg, n, e, addAll = false).also { msg = "" }
                }
            }) { Text(stringResource(if (staged.isEmpty()) R.string.commit_all else R.string.commit_staged)) }
            OutlinedButton(enabled = !busy && unstaged.isNotEmpty(), onClick = { run { GitService.stageAll(dir); null } }) { Text(stringResource(R.string.stage_all)) }
            OutlinedButton(enabled = !busy && gh != null && token != null, onClick = { prDialog = true }) { Text("PR") }
        }
        output?.let { CodeBlock(it) }

        if (staged.isNotEmpty()) {
            SectionTitle(stringResource(R.string.staged_changes) + " (${staged.size})")
            staged.forEach { f -> FileRow(f.path, f.staged!!, onClick = { diffFor = f to true }, actions = {
                TextButton(onClick = { run { GitService.unstage(dir, f.path); null } }, contentPadding = PaddingValues(4.dp)) { Text("−", fontSize = 18.sp) }
            }) }
        }
        SectionTitle(stringResource(R.string.changes) + " (${unstaged.size})")
        if (files.isEmpty()) Text(stringResource(R.string.no_changes), color = MaterialTheme.colorScheme.onSurfaceVariant)
        unstaged.forEach { f -> FileRow(f.path, f.unstaged!!, onClick = { diffFor = f to false }, actions = {
            TextButton(onClick = { run { GitService.discard(dir, f.path, f.unstaged == "U"); null } }, contentPadding = PaddingValues(4.dp)) { Text("↺", fontSize = 16.sp) }
            TextButton(onClick = { run { GitService.stage(dir, f.path); null } }, contentPadding = PaddingValues(4.dp)) { Text("+", fontSize = 18.sp) }
        }) }

        if (gh != null) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.issues), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = {   // v1.3.5: public repos' issues load without sign-in
                    scope.launch { issues = try { GitHubApi(token, anonymousFallback = true).issues(gh.first, gh.second) } catch (e: Exception) { output = e.message; emptyList() } }
                }) { Text(stringResource(R.string.load_issues)) }
            }
            if (token == null) Text(stringResource(R.string.github_needed), color = MaterialTheme.colorScheme.onSurfaceVariant)
            issues?.let { list ->
                if (list.isEmpty()) Text(stringResource(R.string.no_issues), color = MaterialTheme.colorScheme.onSurfaceVariant)
                list.forEach { iss -> Card(onClick = { openIssue = iss }, modifier = Modifier.fillMaxWidth()) { Text("#${iss.number}  ${iss.title}", modifier = Modifier.padding(12.dp)) } }
            }
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showHistory = !showHistory }) {
            Text((if (showHistory) "▾ " else "▸ ") + stringResource(R.string.history) + " (${commits.size})", style = MaterialTheme.typography.titleSmall)
        }
        if (showHistory) commits.forEach { c ->
            Column(Modifier.fillMaxWidth().clickable { commitShown = c }.padding(vertical = 4.dp)) {
                Ltr { Text("${c.short}  ${c.message.lineSequence().first()}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(c.author + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.time)), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmPush) ConfirmDialog(stringResource(R.string.push), stringResource(R.string.push_confirm, branches?.current ?: ""), stringResource(R.string.push),
        onConfirm = { confirmPush = false; run { GitService.push(dir, token) } }, onDismiss = { confirmPush = false })
    if (newBranch) TextInputDialog(stringResource(R.string.new_branch), stringResource(R.string.branch_name), "", stringResource(R.string.create),
        onConfirm = { b -> newBranch = false; run { GitService.createBranch(dir, b, true) } }, onDismiss = { newBranch = false })
    diffFor?.let { (f, st) -> FileDiffDialog(dir, f, st) { diffFor = null } }
    commitShown?.let { c ->
        var text by remember(c) { mutableStateOf<String?>(null) }
        LaunchedEffect(c) { text = try { GitService.showCommit(dir, c.id) } catch (e: Exception) { e.message } }
        FullDialog(c.short + " " + c.message.lineSequence().first(), onDismiss = { commitShown = null }) {
            if (text == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else UnifiedDiffView(text!!.lines())
        }
    }
    if (prDialog && gh != null) {
        val head = branches?.current ?: "main"
        PrDialog(gh, token!!, head, onSubmit = { title, body, base ->
            run { GitService.push(dir, token, head) + "\n" + GitHubApi(token).createPr(gh.first, gh.second, title, body, head, base) }
        }) { prDialog = false }
    }
    openIssue?.let { iss ->
        AlertDialog(
            onDismissRequest = { openIssue = null },
            title = { Text("#${iss.number} ${iss.title}") },
            text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) { MarkdownText(iss.body ?: "") } },
            confirmButton = {
                TextButton(onClick = {
                    val prompt = context.getString(R.string.fix_issue_prompt, iss.number, iss.title)
                    openIssue = null
                    scope.launch { nav.navigate(Routes.chat(newChat(project, "agent", prompt))) }
                }) { Text(stringResource(R.string.fix_with_agent)) }
            },
            dismissButton = { TextButton(onClick = { openIssue = null }) { Text(stringResource(R.string.close)) } }
        )
    }
}

@Composable
private fun SectionTitle(t: String) { Text(t, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp)) }

@Composable
private fun FileRow(path: String, status: String, onClick: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val color = when (status) { "A", "U" -> CodeColors.addedText; "D" -> CodeColors.removedText; "C" -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.tertiary }
    Ltr {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
            Text(status, color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
            Column(Modifier.weight(1f)) {
                Text(path.substringAfterLast('/'), fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1)
                if (path.contains('/')) Text(path.substringBeforeLast('/'), fontSize = 10.sp, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            actions()
        }
    }
}

@Composable
fun FullDialog(title: String, onDismiss: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(8.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Ltr { Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)) }
                    actions()
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                Column(Modifier.weight(1f)) { content() }
            }
        }
    }
}

@Composable
fun UnifiedDiffView(lines: List<String>) {
    Ltr {
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            Column {
                lines.take(5000).forEach { l ->
                    val (bg, fg) = when {
                        l.startsWith("+++") || l.startsWith("---") || l.startsWith("diff ") || l.startsWith("index ") -> Color.Transparent to MaterialTheme.colorScheme.outline
                        l.startsWith("+") -> CodeColors.added to CodeColors.addedText
                        l.startsWith("-") -> CodeColors.removed to CodeColors.removedText
                        l.startsWith("@@") -> Color.Transparent to MaterialTheme.colorScheme.primary
                        else -> Color.Transparent to MaterialTheme.colorScheme.onSurface
                    }
                    Text(l.ifEmpty { " " }, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp, color = fg, modifier = Modifier.background(bg).padding(horizontal = 4.dp))
                }
            }
        }
    }
}

/** Diff of one changed file: staged = HEAD↔index, unstaged = index(or HEAD)↔working tree. Unified or side-by-side. */
@Composable
private fun FileDiffDialog(dir: File, f: ChangedFile, staged: Boolean, onDismiss: () -> Unit) {
    var sideBySide by remember { mutableStateOf(false) }
    var texts by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(f, staged) {
        texts = withContext(Dispatchers.IO) {
            try {
                if (staged) (GitService.headContent(dir, f.path) ?: "") to (GitService.indexContent(dir, f.path) ?: "")
                else (GitService.indexContent(dir, f.path) ?: GitService.headContent(dir, f.path) ?: "") to (File(dir, f.path).takeIf { it.isFile }?.readText() ?: "")
            } catch (e: Exception) { "" to "⚠ ${e.message}" }
        }
    }
    FullDialog(f.path, onDismiss, actions = {
        TextButton(onClick = { sideBySide = !sideBySide }) { Text(stringResource(if (sideBySide) R.string.unified else R.string.side_by_side)) }
    }) {
        val t = texts
        if (t == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@FullDialog }
        val a = t.first.lines(); val b = t.second.lines()
        if (!sideBySide) {
            val patch = DiffUtils.diff(a, b)
            UnifiedDiffView(UnifiedDiffUtils.generateUnifiedDiff("a/${f.path}", "b/${f.path}", a, patch, 3))
        } else {
            val rows = remember(t) { DiffRowGenerator.create().showInlineDiffs(false).ignoreWhiteSpaces(false).build().generateDiffRows(a, b) }
            Ltr {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                    Column {
                        rows.take(5000).forEach { r ->
                            Row {
                                val (lb, rb) = when (r.tag) {
                                    DiffRow.Tag.INSERT -> Color.Transparent to CodeColors.added
                                    DiffRow.Tag.DELETE -> CodeColors.removed to Color.Transparent
                                    DiffRow.Tag.CHANGE -> CodeColors.removed to CodeColors.added
                                    else -> Color.Transparent to Color.Transparent
                                }
                                Text(r.oldLine.ifEmpty { " " }, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                                    modifier = Modifier.width(320.dp).background(lb).padding(horizontal = 3.dp))
                                Box(Modifier.width(1.dp).height(13.dp).background(MaterialTheme.colorScheme.outlineVariant))
                                Text(r.newLine.ifEmpty { " " }, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                                    modifier = Modifier.width(320.dp).background(rb).padding(horizontal = 3.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrDialog(gh: Pair<String, String>, token: String, head: String, onSubmit: (String, String, String) -> Unit, onDismiss: () -> Unit) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    var confirmStep by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { base = try { GitHubApi(token).defaultBranch(gh.first, gh.second) } catch (e: Exception) { "main" } }
    if (!confirmStep) AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.create_pr)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.pr_head, head), style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(base, { base = it }, label = { Text(stringResource(R.string.pr_base)) }, singleLine = true)
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.pr_title)) }, singleLine = true)
                OutlinedTextField(body, { body = it }, label = { Text(stringResource(R.string.pr_body)) }, minLines = 3)
            }
        },
        confirmButton = { TextButton(enabled = title.isNotBlank() && base.isNotBlank(), onClick = { confirmStep = true }) { Text(stringResource(R.string.next)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    ) else ConfirmDialog(stringResource(R.string.create_pr), stringResource(R.string.pr_confirm, head, base, "${gh.first}/${gh.second}"), stringResource(R.string.confirm_yes),
        onConfirm = { onSubmit(title, body, base); onDismiss() }, onDismiss = onDismiss)
}
