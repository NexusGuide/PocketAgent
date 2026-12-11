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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.pocketagent.app.ui.theme.forContent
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

/** Creates a general (non-project) chat, optionally sending a first message (with attachments). */
suspend fun newGeneralChat(prompt: String? = null, attachments: List<com.pocketagent.app.data.Attachment> = emptyList()): Long {
    val app = PocketAgentApp.instance
    val s = app.settings.state.value
    val p = app.secure.provider(s.chatProvider.ifBlank { null }) ?: app.secure.providers.value.firstOrNull()
    val model = if (p != null && p.id == s.chatProvider && s.chatModel.isNotBlank()) s.chatModel else p?.model
    val id = app.db.chatDao().insertChat(ChatEntity(projectName = AgentManager.GENERAL, title = "", providerId = p?.id, model = model, mode = "ask", effort = app.settings.lastEffort.key))
    if (prompt != null) app.agent.send(id, prompt, attachments)
    return id
}

/** "5 min ago"-style label (Persian digits in a Persian UI). */
@Composable
fun relativeTime(t: Long): String {
    val fa = androidx.compose.ui.platform.LocalConfiguration.current.locales.get(0)?.language == "fa"
    fun n(v: Long) = if (fa) com.pocketagent.app.util.Bidi.persianDigits(v.toString()) else v.toString()
    val d = ((System.currentTimeMillis() - t) / 60_000L).coerceAtLeast(0)
    return when {
        d < 1 -> stringResource(R.string.just_now)
        d < 60 -> stringResource(R.string.min_ago, n(d))
        d < 24 * 60 -> stringResource(R.string.hours_ago, n(d / 60))
        else -> stringResource(R.string.days_ago, n(d / (24 * 60)))
    }
}

// ============================================================ Main shell: Chat · Code · Tasks (+ drawer)

@Composable
fun MainScreen(nav: NavController) {
    val section by HomeNav.section.collectAsStateWithLifecycle()
    val tabs = listOf(stringResource(R.string.nav_chat), stringResource(R.string.nav_code), stringResource(R.string.nav_tasks))
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
    AppDrawer(nav, drawer, currentSection = section) {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(section, transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (fadeIn(tween(240)) + slideInHorizontally(tween(300)) { it / 6 * dir }) togetherWith (fadeOut(tween(160)) + slideOutHorizontally(tween(240)) { -it / 8 * dir })
            }, label = "section", modifier = Modifier.fillMaxSize()) { s ->
                when (s) {
                    0 -> ChatHome(nav)
                    1 -> CodeHome(nav)
                    else -> Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 58.dp)) { TasksList(nav) }
                }
            }
            // top bar: drawer · pill nav · new chat
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(painterResource(R.drawable.ic_line_menu), stringResource(R.string.open_menu), { scope.launch { drawer.open() } })
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { PillNav(tabs, section, { HomeNav.section.value = it }) }
                GlassIconButton(painterResource(R.drawable.ic_line_new_chat), stringResource(R.string.new_chat), { scope.launch { nav.navigate(Routes.chat(newGeneralChat())) } })
            }
        }
    }
}

// ============================================================ Chat section (home)

private data class Suggestion(val title: Int, val sub: String, val icon: Int, val tint: Color, val action: () -> Unit)

@Composable
private fun ChatHome(nav: NavController) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    val chats by app.db.chatDao().chatsFor(AgentManager.GENERAL).collectAsStateWithLifecycle(emptyList())
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    val s by app.settings.state.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("")) }
    val atts = rememberComposerAttachments()
    val voice = rememberVoiceInput { t -> input = androidx.compose.ui.text.input.TextFieldValue(t, androidx.compose.ui.text.TextRange(t.length)) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val g = LocalGlass.current
    val last = chats.firstOrNull()
    val name = displayName()

    fun prefill(text: String) {
        input = androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length))
        runCatching { focus.requestFocus() }
    }
    // "find & fix a bug" opens an agent chat in the most recently used project (the general chat has no project tools)
    var lastProject by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        lastProject = app.db.chatDao().latestProjectChat(AgentManager.GENERAL)?.projectName?.takeIf { app.projects.dir(it).exists() }
            ?: app.projects.projects.value.firstOrNull()
    }
    val pBug = stringResource(R.string.prompt_bug); val pTr = stringResource(R.string.prompt_translate); val pPlan = stringResource(R.string.prompt_plan)
    val suggestions = listOf(
        Suggestion(R.string.sug_project_title, stringResource(R.string.sug_project_sub), R.drawable.ic_line_folder_plus, g.accent.primary) { showCreate = true },
        Suggestion(R.string.sug_bug_title, lastProject?.let { stringResource(R.string.sug_bug_sub_in, it) } ?: stringResource(R.string.sug_bug_sub), R.drawable.ic_line_code, g.accent.secondary) {
            val proj = lastProject
            if (proj == null) prefill(pBug) else scope.launch { val id = newChat(proj, "agent"); ChatDrafts.put(id, pBug); nav.navigate(Routes.chat(id)) }
        },
        Suggestion(R.string.sug_translate_title, stringResource(R.string.sug_translate_sub), R.drawable.ic_line_translate, g.accent.secondary) { prefill(pTr) },
        Suggestion(R.string.sug_plan_title, stringResource(R.string.sug_plan_sub), R.drawable.ic_line_tasks, g.accent.primary) { prefill(pPlan) },
    )
    val provider = app.secure.provider(s.chatProvider.ifBlank { null }) ?: providers.firstOrNull()
    val model = if (provider != null && provider.id == s.chatProvider && s.chatModel.isNotBlank()) s.chatModel else provider?.model ?: ""

    Column(Modifier.fillMaxSize().imePadding()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 60.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(R.drawable.ic_line_sparkles), null, Modifier.size(30.dp), tint = g.accent.primary)
                Spacer(Modifier.height(12.dp))
                Text(if (name != null) stringResource(R.string.greeting_hello, name) else stringResource(R.string.greeting_hello_plain),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(stringResource(R.string.greeting_sub), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(22.dp))
                if (providers.isEmpty()) {
                    GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, padding = PaddingValues(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconTile(painter = painterResource(R.drawable.ic_line_key), size = 32.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.connect_ai_title), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.connect_ai_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.width(8.dp))
                            PillButton(stringResource(R.string.connect), { nav.navigate("accounts") }, style = PillStyle.PRIMARY, small = true)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                suggestions.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { sg ->
                            GlassCard(Modifier.weight(1f).fillMaxHeight(), radius = 18.dp, onClick = sg.action, padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                                Icon(painterResource(sg.icon), null, Modifier.size(22.dp), tint = sg.tint)
                                Spacer(Modifier.height(10.dp))
                                Text(stringResource(sg.title), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(sg.sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (last != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.continue_last), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 6.dp))
                    GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, onClick = { nav.navigate(Routes.chat(last.id)) }) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.ic_line_chat), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            val t = last.title.ifBlank { stringResource(R.string.new_chat) }
                            Text(t, style = MaterialTheme.typography.bodyMedium.forContent(t).copy(fontWeight = FontWeight.Medium, textDirection = TextDirection.Content),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            Text(relativeTime(last.updatedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
        }
        HomeComposer(
            input = input, onInput = { input = it }, focus = focus, model = model.ifBlank { stringResource(R.string.no_provider) }, brand = brandIcon(provider?.type),
            canSend = atts.canSend(input.text) && providers.isNotEmpty(), attachments = atts, voice = voice,
            onModel = { if (providers.isEmpty()) nav.navigate("accounts") else showModelPicker = true },
            onSend = {
                val t = input.text.trim()
                if (atts.canSend(t)) {
                    voice.cancel()
                    val ready = atts.takeReady()
                    input = androidx.compose.ui.text.input.TextFieldValue("")
                    scope.launch { nav.navigate(Routes.chat(newGeneralChat(t, ready))) }
                }
            },
        )
    }
    if (showCreate) NewProjectDialog(nav) { showCreate = false }
    if (showModelPicker) ModelPickerDialog(provider?.id, model, onDismiss = { showModelPicker = false },
        currentEffort = app.settings.lastEffort, onPickEffort = { app.settings.lastEffort = it }) { pid, m ->
        showModelPicker = false
        app.settings.update { it.copy(chatProvider = pid, chatModel = m) }
    }
}

/** Home composer: attachment strip, multi-line input, then + (camera / photo / file), model chip, mic (dictation), send. */
@Composable
private fun HomeComposer(
    input: androidx.compose.ui.text.input.TextFieldValue, onInput: (androidx.compose.ui.text.input.TextFieldValue) -> Unit, focus: androidx.compose.ui.focus.FocusRequester,
    model: String, brand: Int?, canSend: Boolean, attachments: ComposerAttachments, voice: VoiceInput, onModel: () -> Unit, onSend: () -> Unit,
) {
    val g = LocalGlass.current
    var attachMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .clip(RoundedCornerShape(24.dp)).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).border(1.dp, g.stroke, RoundedCornerShape(24.dp))
        .padding(horizontal = 8.dp, vertical = 6.dp)) {
        ComposerAttachmentStrip(attachments)
        Box(Modifier.fillMaxWidth().heightIn(min = 40.dp, max = 180.dp).padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (input.text.isEmpty()) Text(stringResource(if (voice.listening) R.string.voice_listening else R.string.ask_anything),
                color = if (voice.listening) Color(0xFFE5484D) else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            BasicTextField(input, onInput, textStyle = MaterialTheme.typography.bodyLarge.forContent(input.text).copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth().focusRequester(focus))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                ComposerIcon(R.drawable.ic_line_plus, stringResource(R.string.attach), filled = true) { attachMenu = true }
                AttachMenu(attachMenu, { attachMenu = false }, onCamera = attachments::openCamera, onPhoto = attachments::pickPhotos, onFile = attachments::pickFiles)
            }
            Spacer(Modifier.width(6.dp))
            ModelChip(model, brand, onModel, Modifier.weight(1f, fill = false))
            Spacer(Modifier.weight(1f))
            VoiceMicButton(voice) { input.text }
            Spacer(Modifier.width(4.dp))
            SendButton(enabled = canSend, running = false, waiting = attachments.preparing, onSend = onSend)
        }
    }
}

/** Small round composer action (attach, mic). */
@Composable
fun ComposerIcon(icon: Int, description: String, filled: Boolean = false, onClick: () -> Unit) {
    val g = LocalGlass.current
    Box(Modifier.size(36.dp).clip(CircleShape).then(if (filled) Modifier.background(g.cardStrong) else Modifier).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), description, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** Model chip shown in composers: provider mark + model name. */
@Composable
fun ModelChip(model: String, brand: Int?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    Row(modifier.clip(CircleShape).background(g.cardStrong).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (brand != null) androidx.compose.foundation.Image(painterResource(brand), null, Modifier.size(15.dp).clip(CircleShape).background(Color.White).padding(1.dp))
        else Icon(painterResource(R.drawable.ic_line_sparkles), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Ltr { Text(model, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
fun Modifier.animateItemCompat(): Modifier = this

/** Round gradient send / stop button. */
@Composable
fun SendButton(enabled: Boolean, running: Boolean, waiting: Boolean = false, onStop: () -> Unit = {}, onSend: () -> Unit) {
    val g = LocalGlass.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val bg = if (running) Brush.linearGradient(listOf(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.error))
        else if (enabled) Brush.linearGradient(listOf(g.accent.primary, g.accent.secondary)) else SolidColor(g.cardStrong)
    if (waiting && !running) {
        // attachments still preparing: send is held until they are ready
        val desc = stringResource(R.string.attach_preparing)
        Box(Modifier.size(38.dp).clip(CircleShape).background(g.cardStrong).semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = g.accent.primary)
        }
        return
    }
    Box(Modifier.size(38.dp).clip(CircleShape).background(bg).clickable(enabled = enabled || running) {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        if (running) onStop() else onSend()
    }, contentAlignment = Alignment.Center) {
        AnimatedContent(running, label = "send") { r ->
            if (r) Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(Color.White))
            else Icon(painterResource(R.drawable.ic_line_arrow_up), stringResource(R.string.send), tint = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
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
    var storageLost by remember { mutableStateOf(app.projects.storageAccessLost) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { storageLost = app.projects.storageAccessLost; app.projects.refresh(); onPauseOrDispose { } }
    val shown = projects.filter { query.isBlank() || it.contains(query, true) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 60.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding(), bottom = 110.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.projects), style = MaterialTheme.typography.headlineSmall)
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
            // v1.3.4 (PROJ-03): shared-storage projects are hidden because "All files access" was taken away
            if (storageLost) item {
                GlassCard(Modifier.fillMaxWidth(), radius = 18.dp) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.storage_lost_title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.storage_lost_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PillButton(stringResource(R.string.allow_all_files), {
                            if (android.os.Build.VERSION.SDK_INT >= 30) try { context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:" + context.packageName))) }
                                catch (_: Exception) { runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                            else nav.navigate("execution")
                        }, style = PillStyle.PRIMARY, small = true)
                    }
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
            scope.launch { app.db.chatDao().deleteChatsFor(n); app.db.chatDao().deleteProjectSettings(n); app.projects.delete(n) }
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
