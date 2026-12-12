package com.pocketagent.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.git.GhRepo
import com.pocketagent.app.git.GitHubAccount
import com.pocketagent.app.git.GitHubApi
import com.pocketagent.app.git.GitService
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.launch

const val GITHUB_TOKEN_URL = "https://github.com/settings/tokens/new?scopes=repo&description=Pocket%20Agent"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts by app.secure.githubAccounts.collectAsStateWithLifecycle()
    val defaultLogin by app.secure.githubDefault.collectAsStateWithLifecycle()
    var browseLogin by remember { mutableStateOf<String?>(null) }
    val browse = accounts.firstOrNull { it.login == browseLogin } ?: app.secure.defaultAccount()
    val token = browse?.token
    var adding by remember { mutableStateOf(false) }
    var tokenInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf<List<GhRepo>?>(null) }
    var filter by remember { mutableStateOf("") }
    var cloneRepo by remember { mutableStateOf<GhRepo?>(null) }
    var cloneUrlDialog by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<GitHubAccount?>(null) }

    fun loadRepos() = scope.launch {
        val t = token ?: return@launch
        busy = true; error = null; repos = null
        try { repos = GitHubApi(t).repos() } catch (e: Exception) {
            // v1.3.5: a dead sign-in says so in the account's own terms (no "token" for browser sign-ins) and opens the sign-in
            if (e is com.pocketagent.app.git.GhHttpException && e.code == 401) {
                error = context.getString(if (browse?.via == "token") R.string.gh_dead_token else R.string.gh_dead_device, browse?.login ?: "")
                adding = true
            } else error = e.message
        }
        busy = false
    }
    LaunchedEffect(browse?.login) { if (browse != null) loadRepos() else repos = null }

    /** Tests a token with /user and stores it as an account (the first one becomes the default); waiting GitHub requests continue. */
    fun addAccount(t: String, via: String) = scope.launch {
        busy = true; error = null
        val r = app.agent.addGithubAccount(t, via)
        if (r.ok) { tokenInput = ""; adding = false; browseLogin = r.text } else error = r.text
        busy = false
    }

    fun doClone(url: String, projectName: String) = scope.launch {
        val dir = app.projects.dir(projectName)
        if (!app.projects.isValidName(projectName) || dir.exists()) { error = context.getString(R.string.invalid_name); return@launch }
        progress = context.getString(R.string.cloning)
        try {
            GitService.clone(url, dir, token) { p -> progress = p }
            browse?.let { a ->
                app.agent.setProjectGithubAccount(projectName, a.login)
                runCatching { a.identity().let { (n, e) -> GitService.setRepoIdentity(dir, n, e) } }
            }
            app.projects.refresh()
            progress = null
            nav.navigate(Routes.project(projectName)) { popUpTo("home") }
        } catch (e: Exception) {
            dir.deleteRecursively(); app.projects.refresh()
            progress = null; error = e.message ?: e.javaClass.simpleName
        }
    }

    Scaffold(topBar = {
        PaTopBar(title = { Text(stringResource(R.string.github)) }, navigationIcon = { BackButton { nav.popBackStack() } },
            actions = { TextButton(onClick = { cloneUrlDialog = true }) { Text(stringResource(R.string.clone_url)) } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (accounts.isNotEmpty()) item {
                GlassGroup(title = stringResource(R.string.gh_accounts)) {
                    accounts.forEachIndexed { i, a ->
                        if (i > 0) GroupDivider()
                        val isDefault = a.login.equals(defaultLogin, true)
                        var menu by remember { mutableStateOf(false) }
                        SettingRow("@" + a.login, listOfNotNull(a.name, stringResource(if (a.via == "device") R.string.gh_via_device else R.string.gh_via_token),
                            if (isDefault) stringResource(R.string.gh_default) else null).joinToString(" · "),
                            painter = painterResource(R.drawable.ic_brand_github), brand = true, onClick = { browseLogin = a.login },
                            trailing = {
                                Box {
                                    if (a.login == browse?.login) Icon(painterResource(R.drawable.ic_line_check), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                    IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.MoreVert, null, Modifier.size(18.dp)) }
                                    DropdownMenu(menu, { menu = false }) {
                                        if (!isDefault) DropdownMenuItem(text = { Text(stringResource(R.string.gh_make_default)) }, onClick = { menu = false; app.secure.setDefaultGithub(a.login) })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.gh_remove_account), color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; removing = a })
                                    }
                                }
                            })
                    }
                    GroupDivider()
                    SettingRow(stringResource(R.string.gh_add_account), painter = painterResource(R.drawable.ic_line_plus), onClick = { adding = !adding })
                }
            }
            if (accounts.isEmpty() || adding) {
                item {
                    GlassCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.github_signin_title), style = MaterialTheme.typography.titleMedium)
                        DeviceFlowPanel("settings", enabled = !busy, onSuccess = { adding = false }) { t ->
                            app.agent.addGithubAccount(t, "device").let { if (it.ok) null else it.text }
                        }
                        Text(stringResource(R.string.connect_or_token), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                        Text(stringResource(R.string.github_signin_steps), style = MaterialTheme.typography.bodySmall)
                        PillButton(stringResource(R.string.create_token), { openUrl(context, GITHUB_TOKEN_URL) }, small = true)
                        Ltr {
                            OutlinedTextField(tokenInput, { tokenInput = it }, label = { Text("Personal Access Token") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        }
                        PillButton(stringResource(R.string.sign_in), { addAccount(tokenInput, "token") }, style = PillStyle.PRIMARY, enabled = tokenInput.isNotBlank() && !busy)
                    } }
                }
            }
            if (browse != null) {
                item { SectionLabel(stringResource(R.string.gh_repos_of, browse.login)) }
                item {
                    OutlinedTextField(filter, { filter = it }, label = { Text(stringResource(R.string.search_repos)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                repos?.filter { filter.isBlank() || it.fullName.contains(filter, true) }?.let { list ->
                    items(list, key = { it.fullName }) { r ->
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Ltr { Text(r.fullName + if (r.private) "  🔒" else "", fontFamily = FontFamily.Monospace, fontSize = 14.sp) }
                                    r.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2) }
                                }
                                TextButton(enabled = progress == null, onClick = { cloneRepo = r }) { Text(stringResource(R.string.clone)) }
                            }
                        }
                    }
                }
            }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { item { Text("⚠ $it", color = MaterialTheme.colorScheme.error) } }
        }
    }

    removing?.let { a ->
        ConfirmDialog(stringResource(R.string.gh_remove_account), stringResource(R.string.gh_remove_account_msg, a.login), stringResource(R.string.remove), onConfirm = {
            removing = null
            scope.launch { app.db.chatDao().clearGithubAccount(a.login); app.secure.removeGithubAccount(a.login); if (browseLogin == a.login) browseLogin = null }
        }, onDismiss = { removing = null })
    }
    cloneRepo?.let { r ->
        TextInputDialog(stringResource(R.string.clone) + " " + r.fullName, stringResource(R.string.project_name), r.name, stringResource(R.string.clone),
            onConfirm = { n -> cloneRepo = null; doClone(r.cloneUrl, n) }, onDismiss = { cloneRepo = null })
    }
    if (cloneUrlDialog) {
        var url by remember { mutableStateOf("") }
        var pname by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { cloneUrlDialog = false },
            title = { Text(stringResource(R.string.clone_url)) },
            text = { Column {
                Ltr { OutlinedTextField(url, { url = it; if (pname.isBlank() || true) pname = it.trimEnd('/').substringAfterLast('/').removeSuffix(".git") }, label = { Text("https://github.com/owner/repo.git") }, singleLine = true) }
                OutlinedTextField(pname, { pname = it }, label = { Text(stringResource(R.string.project_name)) }, singleLine = true)
            } },
            confirmButton = { TextButton(enabled = url.isNotBlank() && pname.isNotBlank(), onClick = { cloneUrlDialog = false; doClone(url.trim(), pname.trim()) }) { Text(stringResource(R.string.clone)) } },
            dismissButton = { TextButton(onClick = { cloneUrlDialog = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    progress?.let { p ->
        AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.cloning)) },
            text = { Column { LinearProgressIndicator(Modifier.fillMaxWidth()); Spacer(Modifier.height(8.dp)); Text(p) } }, confirmButton = {})
    }
}
