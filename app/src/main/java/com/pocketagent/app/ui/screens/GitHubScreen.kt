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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.git.GhRepo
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
    val token by app.secure.githubToken.collectAsStateWithLifecycle()
    var tokenInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf<List<GhRepo>?>(null) }
    var filter by remember { mutableStateOf("") }
    var cloneRepo by remember { mutableStateOf<GhRepo?>(null) }
    var cloneUrlDialog by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }

    fun loadRepos() = scope.launch {
        busy = true; error = null
        try { repos = GitHubApi(token!!).repos() } catch (e: Exception) { error = e.message }
        busy = false
    }
    LaunchedEffect(token) { if (token != null && repos == null) loadRepos() }

    fun doClone(url: String, projectName: String) = scope.launch {
        val dir = app.projects.dir(projectName)
        if (!app.projects.isValidName(projectName) || dir.exists()) { error = context.getString(R.string.invalid_name); return@launch }
        progress = context.getString(R.string.cloning)
        try {
            GitService.clone(url, dir, token) { p -> progress = p }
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
            if (token == null) {
                item {
                    Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.github_signin_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.github_signin_steps))
                        OutlinedButton(onClick = { openUrl(context, GITHUB_TOKEN_URL) }) { Text(stringResource(R.string.create_token)) }
                        Ltr {
                            OutlinedTextField(tokenInput, { tokenInput = it }, label = { Text("Personal Access Token") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        }
                        Button(enabled = tokenInput.isNotBlank() && !busy, onClick = {
                            scope.launch {
                                busy = true; error = null
                                try {
                                    val (login, _) = GitHubApi(tokenInput.trim()).user()
                                    app.secure.githubLogin = login
                                    app.secure.setGithubToken(tokenInput.trim())
                                    tokenInput = ""
                                } catch (e: Exception) { error = e.message }
                                busy = false
                            }
                        }) { Text(stringResource(R.string.sign_in)) }
                    } }
                }
            } else {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.signed_in_as, app.secure.githubLogin ?: "?"), modifier = Modifier.weight(1f))
                        TextButton(onClick = { app.secure.setGithubToken(null); app.secure.githubLogin = null; repos = null }) { Text(stringResource(R.string.sign_out)) }
                    }
                }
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
