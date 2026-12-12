package com.pocketagent.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.AgentManager
import com.pocketagent.app.data.AppDatabase
import com.pocketagent.app.data.ChatEntity
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.util.ChatExport
import com.pocketagent.app.util.DateGroups
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter

/** Which main section (0 chat · 1 code/projects · 2 tasks) the home screen shows; set by the drawer from any screen. */
object HomeNav {
    val section = MutableStateFlow(0)
}

/** Drawer entries: chats, projects, code (last project), tasks. */
private enum class DrawerSection(val label: Int, val icon: Int) {
    CHATS(R.string.nav_chats, R.drawable.ic_line_chat),
    PROJECTS(R.string.nav_projects, R.drawable.ic_line_folder),
    CODE(R.string.nav_code, R.drawable.ic_line_code),
    TASKS(R.string.nav_tasks, R.drawable.ic_line_tasks),
}

/** Goes back to the home screen showing [section] (0 chat, 1 projects, 2 tasks). */
fun goHome(nav: NavController, section: Int) {
    HomeNav.section.value = section
    if (nav.currentDestination?.route != "home" && !nav.popBackStack("home", false)) nav.navigate("home")
}

/** Opens a general chat, replacing the chat screen that is currently shown (so Back returns home). */
fun openChat(nav: NavController, id: Long) {
    nav.navigate(Routes.chat(id)) { popUpTo("chat/{id}") { inclusive = true }; launchSingleTop = true }
}

/**
 * App drawer shared by the home and chat screens: sections with line icons, search over chat titles and content,
 * Pinned + date-grouped recent chats, long-press menu (pin, rename, move to project, export/share, delete),
 * profile + settings at the bottom and a round New-chat button.
 */
@Composable
fun AppDrawer(nav: NavController, drawer: DrawerState, currentChatId: Long? = null, currentSection: Int = 0, gesturesEnabled: Boolean = true,
              content: @Composable () -> Unit) {
    ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = gesturesEnabled || drawer.isOpen, drawerContent = {
        val w = (LocalConfiguration.current.screenWidthDp * 0.84f).coerceAtMost(340f).dp
        ModalDrawerSheet(Modifier.width(w), drawerContainerColor = if (LocalGlass.current.dark) Color(0xFF12131B) else Color(0xFFF8F8FC),
            drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp), windowInsets = WindowInsets(0)) {
            DrawerBody(nav, drawer, currentChatId, currentSection)
        }
    }, content = content)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerBody(nav: NavController, drawer: DrawerState, currentChatId: Long?, currentSection: Int) {
    val app = PocketAgentApp.instance
    val dao = app.db.chatDao()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val chats by dao.chatsFor(AgentManager.GENERAL).collectAsStateWithLifecycle(emptyList())
    // v1.4 batch 2: message text through the FTS4 index (titles still by LIKE); symbols-only queries fall back to LIKE
    val found by remember(query) {
        val match = com.pocketagent.app.agent.SessionSearch.ftsQuery(query)
        when {
            query.isBlank() -> kotlinx.coroutines.flow.flowOf(emptyList<ChatEntity>())
            match == null -> dao.searchChats(AgentManager.GENERAL, AppDatabase.likePattern(query.trim()))
            else -> dao.searchChatsFts(AgentManager.GENERAL, AppDatabase.likePattern(query.trim()), match)
        }
    }
        .collectAsStateWithLifecycle(emptyList())
    var renaming by remember { mutableStateOf<ChatEntity?>(null) }
    var moving by remember { mutableStateOf<ChatEntity?>(null) }
    var deleting by remember { mutableStateOf<ChatEntity?>(null) }
    val userLabel = stringResource(R.string.you)
    val appLabel = stringResource(R.string.app_name)

    fun close() = scope.launch { drawer.close() }
    fun open(c: ChatEntity) { close(); if (c.id != currentChatId) openChat(nav, c.id) }
    fun share(c: ChatEntity) = scope.launch {
        val msgs = dao.messages(c.id).map { ChatExport.Msg(it.role, it.content) }
        val text = ChatExport.markdown(c.title, msgs, userLabel, appLabel)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, c.title).putExtra(Intent.EXTRA_TEXT, text)
        runCatching { context.startActivity(Intent.createChooser(send, c.title.ifBlank { appLabel })) }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Text(appLabel, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp))
        // search
        Row(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(g.cardStrong).border(1.dp, g.stroke, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_line_search), null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text(stringResource(R.string.search_chats), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1)
                BasicTextField(query, { query = it }, singleLine = true, cursorBrush = SolidColor(cs.primary), modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyMedium.forContent(query).copy(color = cs.onSurface, textDirection = TextDirection.Content))
            }
            if (query.isNotEmpty()) Icon(painterResource(R.drawable.ic_line_close), stringResource(R.string.close), Modifier.size(18.dp).clip(CircleShape).clickable { query = "" }, tint = cs.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
            if (query.isBlank()) {
                items(DrawerSection.entries, key = { "sec_" + it.name }) { s ->
                    val selected = when (s) { DrawerSection.CHATS -> currentSection == 0; DrawerSection.PROJECTS -> currentSection == 1 && currentChatId == null; DrawerSection.TASKS -> currentSection == 2 && currentChatId == null; else -> false }
                    DrawerRow(stringResource(s.label), painterResource(s.icon), selected, onClick = {
                        close()
                        when (s) {
                            DrawerSection.CHATS -> goHome(nav, 0)
                            DrawerSection.PROJECTS -> goHome(nav, 1)
                            DrawerSection.TASKS -> goHome(nav, 2)
                            DrawerSection.CODE -> scope.launch {
                                val last = dao.latestProjectChat(AgentManager.GENERAL)?.projectName?.takeIf { app.projects.dir(it).exists() }
                                if (last != null) nav.navigate(Routes.project(last)) else goHome(nav, 1)
                            }
                        }
                    })
                }
                item(key = "div") { HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), thickness = 0.8.dp, color = g.divider) }
                val pinned = chats.filter { it.pinned }
                val rest = chats.filterNot { it.pinned }
                if (pinned.isNotEmpty()) {
                    item(key = "h_pinned") { DrawerHeader(stringResource(R.string.pinned)) }
                    items(pinned, key = { "p" + it.id }) { c ->
                        ChatRow(c, c.id == currentChatId, { open(c) }, { renaming = c }, { moving = c }, { share(c) }, { deleting = c })
                    }
                }
                if (rest.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    DateGroups.group(rest, now) { it.updatedAt }.forEach { (bucket, list) ->
                        item(key = "h_$bucket") { DrawerHeader(bucketLabel(bucket, now)) }
                        items(list, key = { "c" + it.id }) { c ->
                            ChatRow(c, c.id == currentChatId, { open(c) }, { renaming = c }, { moving = c }, { share(c) }, { deleting = c })
                        }
                    }
                }
                if (chats.isEmpty()) item(key = "empty") {
                    Text(stringResource(R.string.no_chats_yet), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(14.dp))
                }
            } else {
                if (found.isEmpty()) item(key = "none") {
                    Text(stringResource(R.string.no_results), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(14.dp))
                }
                items(found, key = { "s" + it.id }) { c ->
                    ChatRow(c, c.id == currentChatId, { open(c) }, { renaming = c }, { moving = c }, { share(c) }, { deleting = c })
                }
            }
        }

        // bottom: profile + settings, round New-chat button
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { close(); nav.navigate("settings") }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(userInitials(), size = 34.dp) { close(); nav.navigate("settings") }
                Spacer(Modifier.width(10.dp))
                Text(displayName() ?: stringResource(R.string.settings), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
            GlassIconButton(painterResource(R.drawable.ic_line_settings), stringResource(R.string.settings), { close(); nav.navigate("settings") }, size = 40.dp)
            Spacer(Modifier.width(10.dp))
            val haptic = LocalHapticFeedback.current
            Box(Modifier.size(52.dp).shadow(10.dp, CircleShape, ambientColor = g.accent.primary, spotColor = g.accent.primary).clip(CircleShape)
                .background(Brush.linearGradient(listOf(g.accent.primary, g.accent.secondary)))
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch { drawer.close(); openChat(nav, newGeneralChat()) }
                }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_line_new_chat), stringResource(R.string.new_chat), Modifier.size(22.dp), tint = Color.White)
            }
        }
    }

    renaming?.let { c ->
        TextInputDialog(stringResource(R.string.rename_chat), stringResource(R.string.name), c.title, stringResource(R.string.save),
            onConfirm = { t -> renaming = null; scope.launch { dao.rename(c.id, t) } }, onDismiss = { renaming = null })
    }
    moving?.let { c ->
        val projects by app.projects.projects.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { app.projects.refresh() }
        AlertDialog(onDismissRequest = { moving = null }, title = { Text(stringResource(R.string.move_to_project)) }, text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                if (projects.isEmpty()) Text(stringResource(R.string.no_projects_yet), color = cs.onSurfaceVariant)
                projects.forEach { p ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                        moving = null
                        scope.launch {
                            app.agent.stop(c.id)
                            dao.moveToProject(c.id, p)
                            Toast.makeText(context, context.getString(R.string.moved_to, p), Toast.LENGTH_SHORT).show()
                            if (c.id == currentChatId) { drawer.close(); goHome(nav, 0) }
                        }
                    }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_line_folder), null, Modifier.size(18.dp), tint = cs.primary)
                        Spacer(Modifier.width(10.dp))
                        Ltr { Text(p, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { moving = null }) { Text(stringResource(R.string.cancel)) } })
    }
    deleting?.let { c ->
        ConfirmDialog(stringResource(R.string.delete_chat), c.title.ifBlank { stringResource(R.string.new_chat) }, stringResource(R.string.delete), onConfirm = {
            deleting = null
            app.agent.stop(c.id)
            scope.launch {
                dao.deleteChat(c.id)
                if (c.id == currentChatId) { drawer.close(); goHome(nav, 0) }
            }
        }, onDismiss = { deleting = null })
    }
}

@Composable
private fun bucketLabel(b: DateGroups.Bucket, now: Long): String = when (b) {
    DateGroups.Bucket.Today -> stringResource(R.string.today)
    DateGroups.Bucket.Yesterday -> stringResource(R.string.yesterday)
    DateGroups.Bucket.Week -> stringResource(R.string.previous_7_days)
    is DateGroups.Bucket.Month -> {
        val locale = LocalConfiguration.current.locales.get(0) ?: java.util.Locale.getDefault()
        val thisYear = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).year
        remember(b, locale, thisYear) { b.ym.format(DateTimeFormatter.ofPattern(if (b.ym.year == thisYear) "LLLL" else "LLLL yyyy", locale)) }
    }
}

@Composable
private fun DrawerHeader(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
private fun DrawerRow(label: String, icon: androidx.compose.ui.graphics.painter.Painter, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (selected) cs.primary else cs.onSurface)
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(c: ChatEntity, selected: Boolean, onOpen: () -> Unit, onRename: () -> Unit, onMove: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val dao = PocketAgentApp.instance.db.chatDao()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val title = c.title.ifBlank { stringResource(R.string.new_chat) }
    Box {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (selected) cs.onSurface.copy(alpha = 0.07f) else Color.Transparent)
            .combinedClickable(onClick = onOpen, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true })
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium.forContent(title).copy(textDirection = TextDirection.Content), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            if (c.pinned) { Spacer(Modifier.width(6.dp)); Icon(painterResource(R.drawable.ic_line_pin), null, Modifier.size(14.dp), tint = cs.onSurfaceVariant) }
        }
        DropdownMenu(menu, { menu = false }) {
            MenuItem(stringResource(if (c.pinned) R.string.unpin else R.string.pin), R.drawable.ic_line_pin) { menu = false; scope.launch { dao.setPinned(c.id, !c.pinned) } }
            MenuItem(stringResource(R.string.rename_chat), R.drawable.ic_line_edit) { menu = false; onRename() }
            MenuItem(stringResource(R.string.move_to_project), R.drawable.ic_line_folder_move) { menu = false; onMove() }
            MenuItem(stringResource(R.string.export_share), R.drawable.ic_line_share) { menu = false; onShare() }
            HorizontalDivider(Modifier.padding(vertical = 4.dp), thickness = 0.8.dp, color = LocalGlass.current.divider)
            MenuItem(stringResource(R.string.delete), R.drawable.ic_line_trash, danger = true) { menu = false; onDelete() }
        }
    }
}

@Composable
fun MenuItem(text: String, icon: Int, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    DropdownMenuItem(text = { Text(text, color = c, style = MaterialTheme.typography.bodyMedium) }, enabled = enabled,
        leadingIcon = { Icon(painterResource(icon), null, Modifier.size(18.dp), tint = c) }, onClick = onClick,
        contentPadding = PaddingValues(horizontal = 14.dp))
}

/** The user's display name (settings name → GitHub login), or null. */
fun displayName(): String? {
    val app = PocketAgentApp.instance
    return app.settings.state.value.gitAuthorName.trim().ifBlank { app.secure.githubLogin?.trim() }?.ifBlank { null }
}
