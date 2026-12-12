package com.pocketagent.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.agent.AgentManager
import com.pocketagent.app.git.*
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** Plain sentence for a GitHub problem (string resources in both languages). */
@Composable
fun ghProblemText(p: GhProblem): String = stringResource(when (p) {
    GhProblem.SIGN_IN -> R.string.gh_err_sign_in
    GhProblem.NO_PERMISSION -> R.string.gh_err_permission
    GhProblem.RATE_LIMIT -> R.string.gh_err_rate_limit
    GhProblem.NOT_FOUND -> R.string.gh_err_not_found
    GhProblem.NOT_MERGEABLE -> R.string.gh_err_not_mergeable
    GhProblem.STALE -> R.string.gh_err_stale
    GhProblem.INVALID -> R.string.gh_err_invalid
    GhProblem.ALREADY_EXISTS -> R.string.gh_err_exists
    GhProblem.NO_COMMITS -> R.string.gh_err_no_commits
    GhProblem.NETWORK -> R.string.gh_err_network
    GhProblem.OTHER -> R.string.gh_err_other
})

/** The project's GitHub repo (owner, name) from origin and the account it uses (null = read anonymously). */
private data class PrCtx(val repo: Pair<String, String>?, val account: GitHubAccount?, val loaded: Boolean)

@Composable
private fun rememberPrCtx(project: String): PrCtx {
    val app = PocketAgentApp.instance
    var ctx by remember(project) { mutableStateOf(PrCtx(null, null, false)) }
    LaunchedEffect(project) {
        val dir = app.projects.dir(project)
        val origin = runCatching { if (GitService.isRepo(dir)) GitService.originUrl(dir) else null }.getOrNull()
        ctx = PrCtx(GitService.parseGithub(origin), app.agent.githubAccountFor(project), true)
    }
    return ctx
}

@Composable
private fun StateChip(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f)).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun prStateChip(pr: GhPull) {
    val cs = MaterialTheme.colorScheme
    when {
        pr.merged -> StateChip(stringResource(R.string.pr_state_merged), Color(0xFFB57CFF))
        pr.state == "closed" -> StateChip(stringResource(R.string.pr_state_closed), cs.error)
        pr.draft -> StateChip(stringResource(R.string.pr_state_draft), cs.outline)
        else -> StateChip(stringResource(R.string.pr_state_open), Color(0xFF3DDC97))
    }
}

@Composable
private fun ErrorBox(problem: GhProblem, raw: String?, onSignIn: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(cs.error.copy(alpha = 0.08f)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(ghProblemText(problem), style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
        if (!raw.isNullOrBlank()) Ltr { Text(raw.take(300), style = MaterialTheme.typography.labelSmall, color = cs.outline, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        if (onSignIn != null && problem == GhProblem.SIGN_IN) PillButton(stringResource(R.string.gh_sign_in_button), onSignIn, style = PillStyle.PRIMARY, small = true)
    }
}

// ============================================================ list

/** v1.4 batch 3: open pull requests of the project's GitHub remote, «PR جدید» from the current branch (draft by default). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullRequestsScreen(nav: NavController, project: String) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ctx = rememberPrCtx(project)
    var reload by remember { mutableIntStateOf(0) }
    var pulls by remember { mutableStateOf<List<GhPull>?>(null) }
    var problem by remember { mutableStateOf<Pair<GhProblem, String?>?>(null) }
    var anonymous by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf(false) }
    var head by remember { mutableStateOf("") }
    LaunchedEffect(ctx, reload) {
        val repo = ctx.repo ?: return@LaunchedEffect
        problem = null
        try {
            val api = GitHubApi(ctx.account?.token, anonymousFallback = true)
            pulls = api.pulls(repo.first, repo.second)
            anonymous = api.anonymous
        } catch (e: Exception) { problem = GhErrors.classify(e, ctx.account != null) to e.message; pulls = null }
        head = runCatching { GitService.currentBranch(app.projects.dir(project)) }.getOrDefault("")
    }
    Scaffold(containerColor = Color.Transparent, topBar = {
        PaTopBar(title = { Column {
            Text(stringResource(R.string.pull_requests), maxLines = 1)
            ctx.repo?.let { Ltr { Text("${it.first}/${it.second}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) } }
        } }, navigationIcon = { BackButton { nav.popBackStack() } },
            actions = { IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) } })
    }, floatingActionButton = {
        if (ctx.repo != null && ctx.account != null) ExtendedFloatingActionButton(onClick = { create = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.pr_new)) })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                !ctx.loaded -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                ctx.repo == null -> item { EmptyState("🔀", stringResource(R.string.pr_no_remote_title), stringResource(R.string.pr_no_remote_body)) }
                problem != null -> item { ErrorBox(problem!!.first, problem!!.second) { nav.navigate("github") } }
                pulls == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else -> {
                    if (anonymous) item { Text(stringResource(R.string.pr_read_anonymous), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (pulls!!.isEmpty()) item { EmptyState("✓", stringResource(R.string.pr_none_title), stringResource(R.string.pr_none_body)) }
                    items(pulls!!, key = { it.number }) { pr ->
                        GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, onClick = { nav.navigate(Routes.pr(project, pr.number)) }) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Ltr { Text("#${pr.number}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline) }
                                    Spacer(Modifier.width(8.dp))
                                    prStateChip(pr)
                                    Spacer(Modifier.weight(1f))
                                    Text("@" + pr.user, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                                Text(pr.title, style = MaterialTheme.typography.titleSmall.forContent(pr.title), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Ltr { Text("${pr.head} → ${pr.base}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
    if (create && ctx.repo != null && ctx.account != null) {
        val repo = ctx.repo
        CreatePrDialog(repo, ctx.account.token, head, onDone = { url -> create = false; reload++; Toast.makeText(context, context.getString(R.string.pr_created, url), Toast.LENGTH_LONG).show() },
            onDismiss = { create = false }, project = project)
    }
}

/**
 * «PR جدید»: title, description, base (the repo's default branch), «پیش‌نویس» on by default. Confirm step in plain words,
 * then the current branch is pushed and the PR opened.
 */
@Composable
fun CreatePrDialog(repo: Pair<String, String>, token: String, head: String, project: String, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf(true) }
    var confirmStep by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Pair<GhProblem, String?>?>(null) }
    LaunchedEffect(Unit) {
        base = runCatching { GitHubApi(token).defaultBranch(repo.first, repo.second) }.getOrDefault("main")
        if (title.isBlank()) title = runCatching { GitService.commits(app.projects.dir(project), 1).firstOrNull()?.message?.lineSequence()?.firstOrNull() }.getOrNull() ?: head
    }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text(stringResource(if (confirmStep) R.string.pr_confirm_title else R.string.create_pr)) }, text = {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!confirmStep) {
                Ltr { Text("$head → ${base.ifBlank { "…" }}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.pr_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(body, { body = it }, label = { Text(stringResource(R.string.pr_body)) }, minLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(base, { base = it }, label = { Text(stringResource(R.string.pr_base)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                SwitchRow(stringResource(R.string.pr_draft), stringResource(R.string.pr_draft_desc), draft) { draft = it }
            } else {
                Text(stringResource(if (draft) R.string.pr_confirm_body_draft else R.string.pr_confirm_body_ready, head, base, "${repo.first}/${repo.second}"), style = MaterialTheme.typography.bodyMedium)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            problem?.let { (p, raw) -> ErrorBox(p, raw, null) }
        }
    }, confirmButton = {
        if (!confirmStep) TextButton(enabled = title.isNotBlank() && base.isNotBlank() && head.isNotBlank(), onClick = { confirmStep = true }) { Text(stringResource(R.string.next)) }
        else TextButton(enabled = !busy, onClick = {
            busy = true; problem = null
            scope.launch {
                try {
                    val out = GitService.push(app.projects.dir(project), token, head)
                    if (Regex("REJECTED", RegexOption.IGNORE_CASE).containsMatchIn(out)) throw IllegalStateException(out)
                    val pr = GitHubApi(token).openPull(repo.first, repo.second, title.trim(), body.trim(), head, base.trim(), draft)
                    onDone("#${pr.number}")
                } catch (e: Exception) { problem = GhErrors.classify(e) to e.message }
                busy = false
            }
        }) { Text(stringResource(R.string.pr_create_button)) }
    }, dismissButton = { TextButton(enabled = !busy, onClick = { if (confirmStep) confirmStep = false else onDismiss() }) { Text(stringResource(if (confirmStep) R.string.back else R.string.cancel)) } })
}

// ============================================================ detail

/**
 * v1.4 batch 3: one pull request — description, check runs, inline review comments (by file, replies folded) and the
 * conversation; «حل کامنت‌ها با ایجنت», «ادغام» with a confirm card, open on GitHub.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullRequestScreen(nav: NavController, project: String, number: Int) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val ctx = rememberPrCtx(project)
    var reload by remember { mutableIntStateOf(0) }
    var pr by remember { mutableStateOf<GhPull?>(null) }
    var checks by remember { mutableStateOf<List<GhCheck>>(emptyList()) }
    var inline by remember { mutableStateOf<List<GhComment>>(emptyList()) }
    var talk by remember { mutableStateOf<List<GhComment>>(emptyList()) }
    var problem by remember { mutableStateOf<Pair<GhProblem, String?>?>(null) }
    var merging by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    val fa = uiLang() == com.pocketagent.app.util.UiLang.FA
    LaunchedEffect(ctx, reload) {
        val repo = ctx.repo ?: return@LaunchedEffect
        problem = null
        try {
            val api = GitHubApi(ctx.account?.token, anonymousFallback = true)
            val p = api.pull(repo.first, repo.second, number)
            pr = p
            val c = async { runCatching { api.checks(repo.first, repo.second, p.headSha) }.getOrDefault(emptyList()) }
            val i = async { api.pullReviewComments(repo.first, repo.second, number) }
            val t = async { api.pullConversation(repo.first, repo.second, number) }
            checks = c.await(); inline = i.await(); talk = t.await()
        } catch (e: Exception) { problem = GhErrors.classify(e, ctx.account != null) to e.message }
    }
    Scaffold(containerColor = Color.Transparent, topBar = {
        PaTopBar(title = { Ltr { Text("PR #$number", maxLines = 1) } }, navigationIcon = { BackButton { nav.popBackStack() } }, actions = {
            IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
            pr?.url?.takeIf { it.isNotBlank() }?.let { u -> TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }) { Text("GitHub") } }
        })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (problem != null) { ErrorBox(problem!!.first, problem!!.second) { nav.navigate("github") }; return@Column }
            val p = pr ?: run { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
            // header
            GlassCard(Modifier.fillMaxWidth(), radius = 18.dp) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { prStateChip(p); Spacer(Modifier.width(8.dp)); Text("@" + p.user, fontSize = 12.sp, color = cs.onSurfaceVariant) }
                    Text(p.title, style = MaterialTheme.typography.titleMedium.forContent(p.title))
                    Ltr { Text("${p.head} → ${p.base}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = cs.onSurfaceVariant) }
                    Ltr { Text("+${p.additions} −${p.deletions} · ${p.changedFiles} files", fontSize = 11.sp, color = cs.outline) }
                }
            }
            // checks
            val overall = GhParse.overall(checks)
            GlassCard(Modifier.fillMaxWidth(), radius = 18.dp) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(when (overall) {
                        null -> R.string.pr_checks_none; GhCheck.State.SUCCESS, GhCheck.State.NEUTRAL -> R.string.pr_checks_ok
                        GhCheck.State.PENDING -> R.string.pr_checks_pending; GhCheck.State.FAILURE -> R.string.pr_checks_failed
                    }), style = MaterialTheme.typography.labelLarge)
                    checks.forEach { c ->
                        val (dot, col) = when (c.state) {
                            GhCheck.State.SUCCESS -> "✓" to Color(0xFF3DDC97); GhCheck.State.FAILURE -> "✕" to cs.error
                            GhCheck.State.PENDING -> "●" to Color(0xFFE0A030); GhCheck.State.NEUTRAL -> "–" to cs.outline
                        }
                        Row(Modifier.fillMaxWidth().clickable(enabled = c.url != null) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.url))) } },
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(dot, color = col, fontSize = 13.sp, modifier = Modifier.width(20.dp))
                            Ltr { Text(c.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    if (p.mergeableState == "dirty") Text(stringResource(R.string.pr_conflicts), style = MaterialTheme.typography.labelSmall, color = cs.error)
                }
            }
            if (p.body.isNotBlank()) GlassCard(Modifier.fillMaxWidth(), radius = 18.dp) { Box(Modifier.padding(14.dp)) { MarkdownText(p.body) } }
            // inline review comments, by file
            if (inline.isNotEmpty()) {
                Text(stringResource(R.string.pr_review_comments, inline.size), style = MaterialTheme.typography.titleSmall)
                val replies = inline.filter { it.inReplyTo != null }.groupBy { it.inReplyTo }
                inline.filter { it.inReplyTo == null }.groupBy { it.path }.forEach { (path, list) ->
                    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Ltr { Text(path ?: "", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            list.forEach { c ->
                                CommentView(c, showLine = true)
                                replies[c.id]?.forEach { r -> Box(Modifier.padding(start = 14.dp)) { CommentView(r, showLine = false) } }
                            }
                        }
                    }
                }
            }
            if (talk.isNotEmpty()) {
                Text(stringResource(R.string.pr_conversation, talk.size), style = MaterialTheme.typography.titleSmall)
                talk.forEach { c -> GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) { Box(Modifier.padding(12.dp)) { CommentView(c, showLine = false) } } }
            }
            actionError?.let { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = cs.error) }
            // actions
            val open = p.state == "open" && !p.merged
            if (open) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (inline.isNotEmpty() || talk.isNotEmpty()) PillButton(stringResource(R.string.pr_resolve_with_agent), {
                    resolving = true; actionError = null
                    scope.launch {
                        try {
                            val repo = ctx.repo!!
                            val id = app.agent.resolvePrComments(project, repo.first, repo.second, p, inline, talk, fa)
                            nav.navigate(Routes.chat(id))
                        } catch (e: AgentManager.PrBranchException) {
                            actionError = context.getString(when (e.reason) {
                                "fork" -> R.string.pr_resolve_fork; "dirty" -> R.string.pr_resolve_dirty; else -> R.string.pr_resolve_checkout
                            }) + if (e.reason == "checkout") " (" + e.message + ")" else ""
                        } catch (e: Exception) { actionError = e.message }
                        resolving = false
                    }
                }, style = PillStyle.PRIMARY, enabled = !resolving && ctx.account != null)
                PillButton(stringResource(R.string.pr_merge), { merging = true }, style = PillStyle.TONAL, enabled = ctx.account != null && !p.draft)
            }
            if (open && ctx.account == null) Text(stringResource(R.string.pr_sign_in_to_act), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            if (open && p.draft) Text(stringResource(R.string.pr_draft_cannot_merge), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
        }
    }
    val p = pr
    if (merging && p != null && ctx.repo != null && ctx.account != null) MergeConfirmCard(p, onMerge = { method ->
        scope.launch {
            try {
                val (ok, msg) = GitHubApi(ctx.account.token).merge(ctx.repo.first, ctx.repo.second, p.number, method, p.headSha)
                merging = false
                if (ok) { Toast.makeText(context, R.string.pr_merged_toast, Toast.LENGTH_SHORT).show(); reload++ } else actionError = msg
            } catch (e: Exception) { merging = false; actionError = context.getString(ghProblemRes(GhErrors.classify(e))) }
        }
    }, onDismiss = { merging = false })
}

fun ghProblemRes(p: GhProblem): Int = when (p) {
    GhProblem.SIGN_IN -> R.string.gh_err_sign_in; GhProblem.NO_PERMISSION -> R.string.gh_err_permission; GhProblem.RATE_LIMIT -> R.string.gh_err_rate_limit
    GhProblem.NOT_FOUND -> R.string.gh_err_not_found; GhProblem.NOT_MERGEABLE -> R.string.gh_err_not_mergeable; GhProblem.STALE -> R.string.gh_err_stale
    GhProblem.INVALID -> R.string.gh_err_invalid; GhProblem.ALREADY_EXISTS -> R.string.gh_err_exists; GhProblem.NO_COMMITS -> R.string.gh_err_no_commits
    GhProblem.NETWORK -> R.string.gh_err_network; GhProblem.OTHER -> R.string.gh_err_other
}

@Composable
private fun CommentView(c: GhComment, showLine: Boolean) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("@" + c.user, style = MaterialTheme.typography.labelMedium, color = cs.onSurface)
            if (showLine && c.line != null) { Spacer(Modifier.width(6.dp)); Ltr { Text("L${c.line}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = cs.outline) } }
            c.reviewState?.let { s ->
                Spacer(Modifier.width(6.dp))
                Text(when (s) { "APPROVED" -> "✓"; "CHANGES_REQUESTED" -> "✎"; else -> "💬" }, fontSize = 11.sp, color = cs.outline)
            }
        }
        MarkdownText(c.body)
    }
}

/** «ادغام»: what will happen in plain words, the merge method (merge / squash / rebase), confirm. */
@Composable
private fun MergeConfirmCard(pr: GhPull, onMerge: (MergeMethod) -> Unit, onDismiss: () -> Unit) {
    var method by remember { mutableStateOf(MergeMethod.MERGE) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text(stringResource(R.string.pr_merge_title, pr.number)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.pr_merge_body, pr.title, pr.head, pr.base), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MergeMethod.entries.forEach { m ->
                    FilterChip(method == m, { method = m }, label = { Text(stringResource(when (m) {
                        MergeMethod.MERGE -> R.string.pr_method_merge; MergeMethod.SQUASH -> R.string.pr_method_squash; MergeMethod.REBASE -> R.string.pr_method_rebase
                    })) })
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(enabled = !busy, onClick = { busy = true; onMerge(method) }) { Text(stringResource(R.string.pr_merge)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}
