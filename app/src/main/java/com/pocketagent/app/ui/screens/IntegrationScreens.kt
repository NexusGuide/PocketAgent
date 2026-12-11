package com.pocketagent.app.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.ProjectConfig
import com.pocketagent.app.data.AppJson
import com.pocketagent.app.data.TerminalEntry
import com.pocketagent.app.mcp.McpPresets
import com.pocketagent.app.mcp.McpServerConfig
import com.pocketagent.app.mcp.McpToolInfo
import com.pocketagent.app.termux.CmdResult
import com.pocketagent.app.termux.TermuxRunner
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** Re-runs [onResume] each time the screen resumes (e.g. after returning from a system settings page). */
@Composable
fun OnResume(onResume: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) onResume() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

// ============================================================ MCP

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val servers by app.secure.mcpServers.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var presetMenu by remember { mutableStateOf(false) }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.mcp_servers)) }, navigationIcon = { BackButton { nav.popBackStack() } }) },
        floatingActionButton = {
            Box {
                ExtendedFloatingActionButton(onClick = { presetMenu = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.add_server)) })
                DropdownMenu(presetMenu, { presetMenu = false }) {
                    McpPresets.all.forEach { p ->
                        DropdownMenuItem(text = { Text(p.name) }, onClick = {
                            presetMenu = false
                            val auth = if (p.name == "GitHub") app.secure.githubToken.value?.let { "Bearer $it" } ?: "" else ""
                            editing = McpServerConfig(UUID.randomUUID().toString(), if (p.name == "Custom URL") "" else p.name.substringBefore(" ("), p.url, p.transport, authValue = auth)
                        })
                    }
                }
            }
        }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.mcp_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (servers.isEmpty()) item { Text(stringResource(R.string.no_servers), modifier = Modifier.padding(8.dp)) }
            items(servers, key = { it.id }) { s ->
                Card(onClick = { editing = s }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("🔌 " + s.name, style = MaterialTheme.typography.titleSmall)
                            Ltr { Text("${s.transport.uppercase()} · ${s.url}", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            Text(stringResource(R.string.n_tools, s.cachedTools.size), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        Switch(s.enabled, { v -> app.secure.saveMcp(s.copy(enabled = v)); if (!v) app.mcp.disconnect(s.id) })
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
    editing?.let { e -> McpEditDialog(e, onDismiss = { editing = null }) }
}

@Composable
private fun McpEditDialog(initial: McpServerConfig, onDismiss: () -> Unit) {
    val app = PocketAgentApp.instance
    val scope = rememberCoroutineScope()
    var c by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var tryTool by remember { mutableStateOf<McpToolInfo?>(null) }
    val servers by app.secure.mcpServers.collectAsStateWithLifecycle()
    val exists = servers.any { it.id == c.id }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (exists) c.name else stringResource(R.string.add_server)) }, text = {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(c.name, { c = c.copy(name = it) }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(c.url, { c = c.copy(url = it.trim()) }, label = { Text("URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                isError = com.pocketagent.app.util.NetGuard.cleartextToPublic(c.url),
                supportingText = if (com.pocketagent.app.util.NetGuard.cleartextToPublic(c.url)) { { Text(stringResource(R.string.cleartext_warning)) } } else null)
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf("http" to "Streamable HTTP", "sse" to "SSE").forEach { (k, l) ->
                    FilterChip(c.transport == k, { c = c.copy(transport = k) }, label = { Text(l, fontSize = 12.sp) }, modifier = Modifier.padding(end = 6.dp))
                }
            }
            OutlinedTextField(c.authHeader, { c = c.copy(authHeader = it.trim()) }, label = { Text(stringResource(R.string.auth_header)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(c.authValue, { c = c.copy(authValue = it) }, label = { Text(stringResource(R.string.auth_value)) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), supportingText = { Text(stringResource(R.string.stored_encrypted)) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.require_approval_default), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(c.approvalDefault, { c = c.copy(approvalDefault = it) })
            }
            Button(enabled = !busy && c.url.startsWith("http") && c.name.isNotBlank(), onClick = {
                busy = true; msg = null
                scope.launch {
                    try { c = app.mcp.refreshTools(c); msg = "✓ " + c.cachedTools.size + " tools" } catch (e: Exception) { msg = "⚠ ${e.message}" }
                    busy = false
                }
            }) { Text(if (busy) "…" else stringResource(R.string.connect_list_tools)) }
            msg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            c.cachedTools.forEach { t ->
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Ltr { Text(t.name, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.weight(1f).clickable { tryTool = t }) }
                        Text(stringResource(R.string.approval), fontSize = 10.sp)
                        Switch(c.requiresApproval(t.name), { v -> c = c.copy(toolApproval = c.toolApproval + (t.name to v)) }, modifier = Modifier.padding(start = 4.dp))
                    }
                    if (t.description.isNotBlank()) Text(t.description.take(160), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (exists) TextButton(onClick = { app.mcp.disconnect(c.id); app.secure.deleteMcp(c.id); onDismiss() }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = c.name.isNotBlank() && c.url.startsWith("http"), onClick = { app.mcp.disconnect(c.id); app.secure.saveMcp(c); onDismiss() }) { Text(stringResource(R.string.save)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })

    tryTool?.let { t ->
        var args by remember(t) { mutableStateOf("{}") }
        var out by remember(t) { mutableStateOf<String?>(null) }
        var running by remember(t) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { tryTool = null }, title = { Ltr { Text(t.name, fontFamily = FontFamily.Monospace) } }, text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(t.description, style = MaterialTheme.typography.bodySmall)
                CodeBlock(t.inputSchema.toString(), maxChars = 3000)
                OutlinedTextField(args, { args = it }, label = { Text("arguments (JSON)") }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                Button(enabled = !running, onClick = {
                    running = true
                    scope.launch {
                        out = try {
                            val a = AppJson.parseToJsonElement(args).jsonObject
                            val (txt, err) = app.mcp.call(com.pocketagent.app.mcp.McpRoute(c, t), a)
                            (if (err) "⚠ " else "") + txt
                        } catch (e: Exception) { "⚠ ${e.message}" }
                        running = false
                    }
                }) { Text(if (running) "…" else stringResource(R.string.call_tool)) }
                out?.let { CodeBlock(it) }
            }
        }, confirmButton = { TextButton(onClick = { tryTool = null }) { Text(stringResource(R.string.close)) } })
    }
}
