package com.pocketagent.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.agent.ScheduledTask
import com.pocketagent.app.agent.Schedules
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter

private fun whenText(ms: Long, fa: Boolean): String {
    if (ms <= 0) return "—"
    val z = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val s = z.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    return if (fa) Schedules.faNum(s) else s
}

/**
 * v1.4 batch 3: Settings → «کارهای زمان‌بندی‌شده». Each task: prompt, project, schedule in plain words, next run, last
 * result; pause / resume switch, edit, run now, delete. New tasks with the + button (or from the agent's schedule_task card).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledTasksScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tasks by app.agent.schedules.tasks.collectAsStateWithLifecycle()
    val projectNames by app.projects.projects.collectAsStateWithLifecycle()
    val fa = uiLang() == com.pocketagent.app.util.UiLang.FA
    var editing by remember { mutableStateOf<ScheduledTask?>(null) }
    var deleting by remember { mutableStateOf<ScheduledTask?>(null) }
    var logFor by remember { mutableStateOf<ScheduledTask?>(null) }
    Scaffold(containerColor = Color.Transparent, topBar = { PaTopBar(title = { Text(stringResource(R.string.scheduled_tasks)) }, navigationIcon = { BackButton { nav.popBackStack() } }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = {
            val now = System.currentTimeMillis()
            editing = ScheduledTask(id = "", prompt = "", project = projectNames.firstOrNull() ?: "", kind = Schedules.DAILY,
                zone = ZoneId.systemDefault().id, createdAt = now, anchorMillis = now)
        }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.schedule_new)) }) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(stringResource(R.string.scheduled_tasks_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (tasks.isEmpty()) item { EmptyState("🗓", stringResource(R.string.schedule_empty_title), stringResource(R.string.schedule_empty_body)) }
            items(tasks.sortedByDescending { it.createdAt }, key = { it.id }) { t ->
                val last = t.log.lastOrNull()
                GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, onClick = { editing = t }) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(Schedules.describe(t, fa), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(t.project, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            Switch(t.enabled, { on -> app.agent.setScheduleEnabled(t.id, on) })
                        }
                        Text(t.prompt, style = MaterialTheme.typography.bodyMedium.forContent(t.prompt), maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(if (t.enabled) stringResource(R.string.schedule_next, whenText(t.nextRunAt, fa)) else stringResource(R.string.schedule_paused),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        if (last != null) Text((if (last.ok) "✓ " else "⚠ ") + stringResource(R.string.schedule_last, whenText(last.at, fa)) + if (!last.ok) " — " + last.text else "",
                            style = MaterialTheme.typography.labelSmall, color = if (last.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable { logFor = t })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton(stringResource(R.string.schedule_run_now), {
                                scope.launch { val cid = app.agent.runScheduleNow(t.id); Toast.makeText(context, if (cid != null) R.string.task_queued else R.string.schedule_run_failed, Toast.LENGTH_SHORT).show() }
                            }, style = PillStyle.TONAL, small = true)
                            t.lastChatId?.let { cid -> PillButton(stringResource(R.string.schedule_open_last), { nav.navigate(Routes.chat(cid)) }, style = PillStyle.GHOST, small = true) }
                            PillButton(stringResource(R.string.delete), { deleting = t }, style = PillStyle.GHOST, small = true)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
    editing?.let { t -> ScheduleEditDialog(t, onSave = { n -> app.agent.saveSchedule(n); editing = null }, onDismiss = { editing = null }) }
    deleting?.let { t -> ConfirmDialog(stringResource(R.string.schedule_delete_title), stringResource(R.string.schedule_delete_body), stringResource(R.string.delete),
        onConfirm = { app.agent.deleteSchedule(t.id); deleting = null }, onDismiss = { deleting = null }) }
    logFor?.let { t ->
        AlertDialog(onDismissRequest = { logFor = null }, title = { Text(stringResource(R.string.schedule_log)) }, text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                t.log.asReversed().forEach { l -> Text((if (l.ok) "✓ " else "⚠ ") + whenText(l.at, fa) + " — " + l.text, style = MaterialTheme.typography.bodySmall) }
            }
        }, confirmButton = { TextButton(onClick = { logFor = null }) { Text(stringResource(R.string.close)) } })
    }
}

/** Create / edit: prompt, project, kind chips, time (HH:MM), date (once), every N hours, weekday, Wi-Fi / charging. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditDialog(t0: ScheduledTask, onSave: (ScheduledTask) -> Unit, onDismiss: () -> Unit) {
    val app = PocketAgentApp.instance
    val projects by app.projects.projects.collectAsStateWithLifecycle()
    val zone = remember(t0) { Schedules.zoneOf(t0) }
    var prompt by remember { mutableStateOf(t0.prompt) }
    var project by remember { mutableStateOf(t0.project) }
    var kind by remember { mutableStateOf(t0.kind) }
    var time by remember { mutableStateOf("%02d:%02d".format(t0.hour, t0.minute)) }
    var date by remember { mutableStateOf(if (t0.atMillis > 0) Instant.ofEpochMilli(t0.atMillis).atZone(zone).toLocalDate().toString() else LocalDate.now(zone).plusDays(1).toString()) }
    var every by remember { mutableStateOf(if (t0.everyHours > 0) t0.everyHours.toString() else "6") }
    var day by remember { mutableIntStateOf(t0.dayOfWeek) }
    var wifi by remember { mutableStateOf(t0.unmeteredOnly) }
    var charging by remember { mutableStateOf(t0.requiresCharging) }
    var projMenu by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val dayNames = listOf(R.string.day_mon, R.string.day_tue, R.string.day_wed, R.string.day_thu, R.string.day_fri, R.string.day_sat, R.string.day_sun)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(if (t0.id.isEmpty()) R.string.schedule_new else R.string.schedule_edit)) }, text = {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(prompt, { prompt = it }, label = { Text(stringResource(R.string.schedule_prompt)) }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
            Box {
                OutlinedButton(onClick = { projMenu = true }, modifier = Modifier.fillMaxWidth()) { Text(project.ifBlank { stringResource(R.string.schedule_pick_project) }, maxLines = 1) }
                DropdownMenu(projMenu, { projMenu = false }) { projects.forEach { p -> DropdownMenuItem(text = { Text(p) }, onClick = { project = p; projMenu = false }) } }
            }
            FlowRowCompat(spacing = 6.dp) {
                listOf(Schedules.ONCE to R.string.schedule_kind_once, Schedules.DAILY to R.string.schedule_kind_daily, Schedules.HOURS to R.string.schedule_kind_hours,
                    Schedules.WEEKLY to R.string.schedule_kind_weekly).forEach { (k, r) -> FilterChip(kind == k, { kind = k }, label = { Text(stringResource(r)) }) }
            }
            when (kind) {
                Schedules.HOURS -> OutlinedTextField(every, { every = it.filter(Char::isDigit).take(3) }, label = { Text(stringResource(R.string.schedule_every_hours)) }, singleLine = true)
                else -> {
                    if (kind == Schedules.ONCE) OutlinedTextField(date, { date = it.take(10) }, label = { Text(stringResource(R.string.schedule_date)) }, singleLine = true)
                    if (kind == Schedules.WEEKLY) FlowRowCompat(spacing = 4.dp) {
                        dayNames.forEachIndexed { i, r -> FilterChip(day == i + 1, { day = i + 1 }, label = { Text(stringResource(r), fontSize = 12.sp) }) }
                    }
                    OutlinedTextField(time, { time = it.take(5) }, label = { Text(stringResource(R.string.schedule_time)) }, singleLine = true)
                }
            }
            SwitchRow(stringResource(R.string.schedule_wifi), null, wifi) { wifi = it }
            SwitchRow(stringResource(R.string.schedule_charging), null, charging) { charging = it }
            Text(stringResource(R.string.schedule_constraints_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = {
        val ctx = LocalContext.current
        TextButton(onClick = {
            val hm = Schedules.parseTime(time)
            val now = System.currentTimeMillis()
            val at = if (kind == Schedules.ONCE && hm != null) runCatching { ZonedDateTime.ofLocal(LocalDateTime.of(LocalDate.parse(date.trim()), LocalTime.of(hm.first, hm.second)), zone, null).toInstant().toEpochMilli() }.getOrNull() ?: -1L else 0L
            val n = t0.copy(id = t0.id.ifEmpty { Schedules.newId(now, app.agent.schedules.all().size) }, prompt = prompt.trim(), project = project, kind = kind,
                hour = hm?.first ?: -1, minute = hm?.second ?: -1, atMillis = at, everyHours = if (kind == Schedules.HOURS) every.toIntOrNull() ?: 0 else 0, dayOfWeek = day,
                unmeteredOnly = wifi, requiresCharging = charging, enabled = true, createdAt = if (t0.createdAt > 0) t0.createdAt else now,
                anchorMillis = if (kind == Schedules.HOURS && (t0.kind != Schedules.HOURS || t0.everyHours != (every.toIntOrNull() ?: 0) || t0.id.isEmpty())) now else t0.anchorMillis.takeIf { it > 0 } ?: now)
            error = when {
                n.kind != Schedules.HOURS && hm == null -> ctx.getString(R.string.schedule_err_time)
                n.kind == Schedules.ONCE && (at <= now) -> ctx.getString(R.string.schedule_err_past)
                Schedules.validate(n) != null -> ctx.getString(R.string.schedule_err_invalid)
                else -> null
            }
            if (error == null) onSave(n.copy(hour = hm?.first ?: 0, minute = hm?.second ?: 0))
        }) { Text(stringResource(R.string.save)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}
