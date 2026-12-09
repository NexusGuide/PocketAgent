package com.pocketagent.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.MainActivity
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.AgentManager
import com.pocketagent.app.data.ChatEntity
import com.pocketagent.app.git.GitService
import com.pocketagent.app.llm.ProviderType
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.theme.LocalGlass
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Brand mark for a provider type (null → generic icon). */
fun brandIcon(t: ProviderType?): Int? = when (t) {
    ProviderType.OPENAI -> R.drawable.ic_brand_openai
    ProviderType.ANTHROPIC -> R.drawable.ic_brand_anthropic
    ProviderType.GEMINI -> R.drawable.ic_brand_gemini
    ProviderType.OPENROUTER -> R.drawable.ic_brand_openrouter
    ProviderType.DEEPSEEK -> R.drawable.ic_brand_deepseek
    ProviderType.GROQ -> R.drawable.ic_brand_groq
    else -> null
}

fun userInitials(): String {
    val app = PocketAgentApp.instance
    val n = app.settings.state.value.gitAuthorName.ifBlank { app.secure.githubLogin ?: "" }.trim()
    if (n.isEmpty()) return "P"
    val parts = n.split(Regex("\\s+")).filter { it.isNotEmpty() }
    return if (parts.size >= 2) "${parts[0].first()}${parts[1].first()}" else n.take(1)
}

/** Creates a general (non-project) chat, optionally sending a first message. */
suspend fun newGeneralChat(prompt: String? = null): Long {
    val app = PocketAgentApp.instance
    val s = app.settings.state.value
    val p = app.secure.provider(s.chatProvider.ifBlank { null }) ?: app.secure.providers.value.firstOrNull()
    val model = if (p != null && p.id == s.chatProvider && s.chatModel.isNotBlank()) s.chatModel else p?.model
    val id = app.db.chatDao().insertChat(ChatEntity(projectName = AgentManager.GENERAL, title = "", providerId = p?.id, model = model, mode = "ask"))
    if (prompt != null) app.agent.send(id, prompt)
    return id
}

// ============================================================ Main shell: Chat · Code · Tasks

@Composable
fun MainScreen(nav: NavController) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(stringResource(R.string.nav_chat), stringResource(R.string.nav_code), stringResource(R.string.nav_tasks))
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(section, transitionSpec = {
            val dir = if (targetState > initialState) 1 else -1
            (fadeIn(tween(260)) + slideInHorizontally(tween(320)) { it / 6 * dir }) togetherWith (fadeOut(tween(180)) + slideOutHorizontally(tween(260)) { -it / 8 * dir })
        }, label = "section", modifier = Modifier.fillMaxSize()) { s ->
            when (s) {
                0 -> ChatHome(nav)
                1 -> CodeHome(nav)
                else -> Column(Modifier.fillMaxSize().padding(top = 92.dp)) { TasksList(nav) }
            }
        }
        // floating pill nav + avatar
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(46.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { PillNav(tabs, section, { section = it }) }
            Avatar(userInitials()) { nav.navigate("settings") }
        }
    }
}

// ============================================================ Chat section

@Composable
private fun ChatHome(nav: NavController) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val chats by app.db.chatDao().chatsFor(AgentManager.GENERAL).collectAsStateWithLifecycle(emptyList())
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var toDelete by remember { mutableStateOf<ChatEntity?>(null) }
    val g = LocalGlass.current
    val shown = chats.filter { query.isBlank() || it.title.contains(query, true) }

    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 96.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp)) {
                    Text(stringResource(R.string.greeting), style = MaterialTheme.typography.headlineLarge)
                    Text(stringResource(R.string.greeting_sub), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (providers.isEmpty()) item {
                GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(emoji = "🔑")
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.connect_ai_title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.connect_ai_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PillButton(stringResource(R.string.connect), { nav.navigate("accounts") }, style = PillStyle.PRIMARY)
                }
            }
            if (chats.isEmpty()) item {
                EmptyState("💬", stringResource(R.string.empty_chats_title), stringResource(R.string.empty_chats_body))
                // suggestion chips
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.suggest_1, R.string.suggest_2, R.string.suggest_3).forEach { r ->
                        val t = stringResource(r)
                        GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, onClick = { input = t }, padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                            Text("✦  $t", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            } else {
                item { SectionLabel(stringResource(R.string.recent_chats)) }
                items(shown, key = { it.id }) { c ->
                    GlassCard(Modifier.fillMaxWidth().animateItemCompat(), radius = 20.dp, onClick = { nav.navigate(Routes.chat(c.id)) }) {
                        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            val p = providers.firstOrNull { it.id == c.providerId }
                            val b = brandIcon(p?.type)
                            if (b != null) IconTile(painter = painterResource(b), brand = true, size = 34.dp) else IconTile(icon = Icons.Default.Face, size = 34.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.title.ifBlank { stringResource(R.string.new_chat) }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text((c.model ?: "") + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.updatedAt)),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            IconButton(onClick = { toDelete = c }) { Icon(Icons.Default.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
        // quick composer: starts a new general chat
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(28.dp)).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).border(1.dp, g.stroke, RoundedCornerShape(28.dp))
            .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                if (input.isEmpty()) Text(if (chats.isNotEmpty() && query.isEmpty()) stringResource(R.string.ask_anything) else stringResource(R.string.ask_anything), color = MaterialTheme.colorScheme.onSurfaceVariant)
                BasicTextField(input, { input = it }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), maxLines = 6, modifier = Modifier.fillMaxWidth())
            }
            SendButton(enabled = input.isNotBlank() && providers.isNotEmpty(), running = false) {
                val t = input.trim(); input = ""
                scope.launch { nav.navigate(Routes.chat(newGeneralChat(t))) }
            }
        }
    }
    toDelete?.let { c ->
        ConfirmDialog(stringResource(R.string.delete_chat), c.title.ifBlank { stringResource(R.string.new_chat) }, stringResource(R.string.delete),
            onConfirm = { app.agent.stop(c.id); scope.launch { app.db.chatDao().deleteChat(c.id) }; toDelete = null }, onDismiss = { toDelete = null })
    }
}

@Composable
fun Modifier.animateItemCompat(): Modifier = this

/** Round gradient send / stop button. */
@Composable
fun SendButton(enabled: Boolean, running: Boolean, onStop: () -> Unit = {}, onSend: () -> Unit) {
    val g = LocalGlass.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val bg = if (running) Brush.linearGradient(listOf(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.error))
        else if (enabled) Brush.linearGradient(listOf(g.accent.primary, g.accent.secondary)) else SolidColor(g.cardStrong)
    Box(Modifier.size(44.dp).clip(CircleShape).background(bg).clickable(enabled = enabled || running) {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        if (running) onStop() else onSend()
    }, contentAlignment = Alignment.Center) {
        AnimatedContent(running, label = "send") { r ->
            if (r) Box(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(Color.White))
            else Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send), tint = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

// ============================================================ Code section (projects)

@Composable
private fun CodeHome(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val projects by app.projects.projects.collectAsStateWithLifecycle()
    var showCreate by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { app.projects.refresh() }
    val shown = projects.filter { query.isBlank() || it.contains(query, true) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 96.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.projects), style = MaterialTheme.typography.headlineLarge)
                        Text(stringResource(R.string.code_sub), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(stringResource(R.string.new_project), { showCreate = true }, style = PillStyle.PRIMARY, icon = Icons.Default.Add)
                    PillButton(stringResource(R.string.clone), { nav.navigate("github") }, icon = Icons.Default.Share)
                }
            }
            if (projects.isEmpty()) item {
                EmptyState("🧩", stringResource(R.string.empty_projects_title), stringResource(R.string.empty_projects_body))
            }
            items(shown, key = { it }) { name ->
                var menu by remember { mutableStateOf(false) }
                val isGit = remember(name) { GitService.isRepo(app.projects.dir(name)) }
                val tpath = remember(name) { app.projects.termuxPath(name) }
                GlassCard(Modifier.fillMaxWidth(), radius = 22.dp, onClick = { nav.navigate(Routes.project(name)) }) {
                    Row(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(LocalGlass.current.accent.primary.copy(alpha = 0.35f), LocalGlass.current.accent.secondary.copy(alpha = 0.25f)))),
                            contentAlignment = Alignment.Center) { Text(name.take(1).uppercase(), style = MaterialTheme.typography.titleMedium) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Ltr { Text(name, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (isGit) Tag("git")
                                if (tpath != null) Tag("termux")
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.export_zip)) }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = {
                                    menu = false
                                    scope.launch {
                                        try {
                                            val f = app.projects.exportZip(name)
                                            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
                                            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            context.startActivity(Intent.createChooser(send, name))
                                        } catch (e: Exception) { Toast.makeText(context, e.message, Toast.LENGTH_LONG).show() }
                                    }
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; toDelete = name })
                            }
                        }
                    }
                }
            }
        }
        if (projects.size > 4) SearchPill(query, { query = it }, stringResource(R.string.search_projects),
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 14.dp).fillMaxWidth())
    }

    if (showCreate) NewProjectDialog(nav) { showCreate = false }
    toDelete?.let { n ->
        ConfirmDialog(stringResource(R.string.delete_project), stringResource(R.string.delete_project_msg, n), stringResource(R.string.delete), onConfirm = {
            scope.launch { app.db.chatDao().deleteChatsFor(n); app.projects.delete(n) }
            toDelete = null
        }, onDismiss = { toDelete = null })
    }
}

@Composable
fun Tag(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp))
}

@Composable
private fun NewProjectDialog(nav: NavController, onDismiss: () -> Unit) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var initGit by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf<String?>(null) }
    val invalid = stringResource(R.string.invalid_name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_project)) },
        text = {
            Column {
                OutlinedTextField(name, { name = it; err = null }, label = { Text(stringResource(R.string.project_name)) }, singleLine = true, isError = err != null,
                    supportingText = { Text(err ?: stringResource(R.string.project_name_hint)) }, shape = RoundedCornerShape(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(initGit, { initGit = it }); Text(stringResource(R.string.init_git)) }
                Text(stringResource(if (app.projects.usingShared) R.string.project_in_shared else R.string.project_in_private), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val n = name.trim()
                if (!app.projects.isValidName(n) || app.projects.dir(n).exists()) { err = invalid; return@TextButton }
                scope.launch {
                    try {
                        val d = app.projects.create(n)
                        if (initGit) GitService.init(d)
                        onDismiss()
                        nav.navigate(Routes.project(n))
                    } catch (e: Exception) { err = e.message }
                }
            }) { Text(stringResource(R.string.create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ============================================================ Onboarding

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingScreen(nav: NavController, onDone: () -> Unit) {
    val app = PocketAgentApp.instance
    val s by app.settings.state.collectAsStateWithLifecycle()
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    val pager = rememberPagerState { 3 }
    val scope = rememberCoroutineScope()
    val g = LocalGlass.current
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        HorizontalPager(pager, Modifier.weight(1f)) { page ->
            Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                when (page) {
                    0 -> {
                        Box(Modifier.size(132.dp).clip(RoundedCornerShape(40.dp)), contentAlignment = Alignment.Center) {
                            androidx.compose.foundation.Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
                            androidx.compose.foundation.Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize())
                        }
                        Spacer(Modifier.height(28.dp))
                        Text(stringResource(R.string.onb_welcome_title), style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.onb_welcome_body), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(28.dp))
                        Text(stringResource(R.string.language), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        val langs = listOf("system", "fa", "en")
                        SegmentedPill(listOf(stringResource(R.string.lang_system), "فارسی", "English"), langs.indexOf(s.language).coerceAtLeast(0), { i ->
                            app.settings.update { it.copy(language = langs[i]) }; MainActivity.applyLanguage(langs[i])
                        }, Modifier.fillMaxWidth())
                    }
                    1 -> {
                        Text(stringResource(R.string.onb_provider_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.onb_provider_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(20.dp))
                        GlassCard(Modifier.fillMaxWidth()) {
                            ProviderType.entries.forEachIndexed { i, t ->
                                if (i > 0) GroupDivider()
                                val connected = providers.any { it.type == t }
                                val b = brandIcon(t)
                                SettingRow(t.label, null, painter = b?.let { painterResource(it) }, icon = if (b == null) Icons.Default.Build else null, brand = b != null,
                                    onClick = { nav.navigate(Routes.provider("new:" + t.name)) }) {
                                    if (connected) Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF3DDC97)) else PillButton(stringResource(R.string.connect), { nav.navigate(Routes.provider("new:" + t.name)) }, small = true)
                                }
                            }
                        }
                    }
                    else -> {
                        Text(stringResource(R.string.onb_tools_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.onb_tools_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(20.dp))
                        GlassCard(Modifier.fillMaxWidth()) {
                            SettingRow("GitHub", stringResource(R.string.github_sub), painter = painterResource(R.drawable.ic_brand_github), brand = true, onClick = { nav.navigate("github") })
                            GroupDivider()
                            SettingRow("Termux", stringResource(R.string.termux_sub), painter = painterResource(R.drawable.ic_brand_termux), brand = true, onClick = { nav.navigate("execution") })
                        }
                    }
                }
            }
        }
        // dots + buttons
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { i ->
                    val w by androidx.compose.animation.core.animateDpAsState(if (pager.currentPage == i) 22.dp else 8.dp, label = "dot")
                    Box(Modifier.height(8.dp).width(w).clip(CircleShape).background(if (pager.currentPage == i) g.accent.primary else g.cardStrong))
                }
            }
            if (pager.currentPage < 2) {
                TextButton(onClick = onDone) { Text(stringResource(R.string.skip)) }
                Spacer(Modifier.width(6.dp))
                PillButton(stringResource(R.string.next), { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, style = PillStyle.PRIMARY)
            } else PillButton(stringResource(R.string.get_started), onDone, style = PillStyle.PRIMARY)
        }
    }
}
