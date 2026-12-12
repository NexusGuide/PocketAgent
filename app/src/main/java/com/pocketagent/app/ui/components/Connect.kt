package com.pocketagent.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.ConnectionKind
import com.pocketagent.app.agent.ConnectionRequest
import com.pocketagent.app.agent.ConnectionTexts
import com.pocketagent.app.agent.GithubAuthCheck
import com.pocketagent.app.data.MessageEntity
import com.pocketagent.app.git.DeviceFlow
import com.pocketagent.app.ui.screens.brandIcon
import kotlinx.coroutines.launch

/** Icon for a connection kind. */
fun connectionIcon(kind: ConnectionKind): Int = when (kind) {
    ConnectionKind.GITHUB -> R.drawable.ic_brand_github
    ConnectionKind.MCP -> R.drawable.ic_line_plug
    ConnectionKind.SECRET -> R.drawable.ic_line_key
    else -> brandIcon(kind.provider) ?: R.drawable.ic_line_key
}

/** In-chat card for a `request_connection` tool call: a small button that opens the secure sheet, then a ticked "Saved" state. */
@Composable
fun ConnectionCard(m: MessageEntity) {
    val req = remember(m.toolArgs) { ConnectionRequest.parse(m.toolArgs).first } ?: return
    var sheet by rememberSaveable(m.id) { mutableStateOf(false) }
    val ghAccounts by PocketAgentApp.instance.secure.githubAccounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var useError by remember { mutableStateOf<String?>(null) }
    // v1.3.5: the account whose saved sign-in GitHub rejects (from the card's check, or found by a failed «Use @login»)
    var deadLogin by remember(m.id) { mutableStateOf(if (req.signInDead) req.problemLogin else null) }
    var deadVia0 by remember(m.id) { mutableStateOf(req.problemVia) }
    val cs = MaterialTheme.colorScheme
    val title = if (req.kind == ConnectionKind.SECRET) stringResource(R.string.connect_secret_title, req.name ?: "")
        else stringResource(R.string.connect_title, if (req.kind == ConnectionKind.MCP) "MCP · ${req.name}" else req.kind.label)
    GlassCard(Modifier.fillMaxWidth(), radius = 16.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(painter = painterResource(connectionIcon(req.kind)), size = 28.dp, brand = req.kind.provider != null || req.kind == ConnectionKind.GITHUB)
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                when (m.changeStatus) {
                    "saved" -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_line_check), null, tint = cs.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.connect_saved), color = cs.primary, style = MaterialTheme.typography.labelMedium)
                    }
                    "cancelled" -> Text(stringResource(R.string.connect_cancelled), color = cs.outline, style = MaterialTheme.typography.labelMedium)
                    else -> {}
                }
            }
            req.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
            if (m.changeStatus == "pending") {
                // v1.3.5: one status line only — a failed «Use @login» replaces the reason instead of repeating it below it.
                // A dead sign-in (401 / expired) is said in the account's own terms: no "token" for browser sign-ins.
                val deadVia = ghAccounts.firstOrNull { it.login.equals(deadLogin, true) }?.via ?: deadVia0
                val line = when {
                    useError != null -> stringResource(R.string.connect_failed, useError!!)
                    deadLogin != null -> stringResource(if (deadVia == "token") R.string.gh_dead_token else R.string.gh_dead_device, deadLogin!!)
                    else -> req.status?.let { stringResource(R.string.connect_status, it) }
                }
                line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error) }
                if (deadLogin != null && useError == null) Text(stringResource(R.string.gh_public_still_readable), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (m.changeStatus == "pending" && req.kind == ConnectionKind.GITHUB) {
                // v1.3.5: a dead sign-in → the browser sign-in right on the card (primary); it saves the new sign-in on the
                // account (same login: the dead one is replaced) and completes the waiting request
                if (deadLogin != null) DeviceFlowPanel("conn:${m.id}", label = stringResource(R.string.gh_signin_again)) { token ->
                    PocketAgentApp.instance.agent.submitConnection(m.id, token, "device").let { if (it.ok) null else it.text }
                }
                // «Use @login» only for accounts whose sign-in is not known to be dead (it cannot work for those)
                val usable = ghAccounts.filterNot { it.login.equals(deadLogin, true) }
                if (usable.isNotEmpty()) FlowRowCompat {
                    usable.forEach { a ->
                        PillButton(stringResource(R.string.connect_use_account, a.login), {
                            scope.launch {
                                busy = true; useError = null
                                val r = PocketAgentApp.instance.agent.useGithubAccountFor(m.id, a.login)
                                busy = false
                                if (!r.ok) {
                                    if (r.problem == GithubAuthCheck.Problem.REJECTED.name || r.problem == GithubAuthCheck.Problem.EXPIRED.name) {
                                        deadLogin = a.login; deadVia0 = a.via
                                    } else useError = r.text
                                }
                            }
                        }, style = if (deadLogin == null) PillStyle.PRIMARY else PillStyle.GHOST, small = true, enabled = !busy)
                    }
                }
            }
            when (m.changeStatus) {
                "pending" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton(stringResource(R.string.connect_save_btn), { sheet = true }, style = PillStyle.PRIMARY, small = true)
                    Spacer(Modifier.width(6.dp))
                    PillButton(stringResource(R.string.cancel), { PocketAgentApp.instance.agent.cancelConnection(m.id) }, style = PillStyle.GHOST, small = true)
                }
                "saved" -> Text(ConnectionTexts.savedLine(m.content), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                else -> {}
            }
        }
    }
    if (sheet) ConnectSheet(m.id, req) { sheet = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(messageId: Long, req: ConnectionRequest, onDone: () -> Unit) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts by app.secure.githubAccounts.collectAsStateWithLifecycle()
    var value by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit(secret: String, via: String) = scope.launch {
        busy = true; error = null
        val r = app.agent.submitConnection(messageId, secret, via)
        busy = false
        if (r.ok) { value = ""; onDone() } else error = r.text
    }

    ModalBottomSheet(onDismissRequest = { if (!busy) onDone() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(painter = painterResource(connectionIcon(req.kind)), size = 34.dp, brand = req.kind.provider != null || req.kind == ConnectionKind.GITHUB)
                Spacer(Modifier.width(10.dp))
                Text(if (req.kind == ConnectionKind.SECRET) stringResource(R.string.connect_secret_title, req.name ?: "") else stringResource(R.string.connect_title, req.kind.label),
                    style = MaterialTheme.typography.titleMedium)
            }
            req.reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Row(verticalAlignment = Alignment.Top) {
                Icon(painterResource(R.drawable.ic_line_lock), null, Modifier.size(14.dp).padding(top = 2.dp), tint = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.connect_secure_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (req.kind == ConnectionKind.GITHUB) {
                val usable = accounts.filterNot { req.signInDead && it.login.equals(req.problemLogin, true) }
                if (usable.isNotEmpty()) FlowRowCompat {
                    usable.forEach { a ->
                        PillButton(stringResource(R.string.connect_use_account, a.login), {
                            scope.launch {
                                busy = true
                                val r = app.agent.useGithubAccountFor(messageId, a.login)
                                busy = false
                                if (r.ok) onDone() else error = r.text
                            }
                        }, small = true, enabled = !busy)
                    }
                }
                DeviceFlowPanel("conn:$messageId", enabled = !busy, onSuccess = onDone) { token ->
                    app.agent.submitConnection(messageId, token, "device").let { if (it.ok) null else it.text }
                }
                Text(stringResource(R.string.connect_or_token), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            } else req.kind.provider?.keyUrl?.takeIf { it.isNotBlank() }?.let { url ->
                TextButton(onClick = { openUrl(context, url) }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.get_api_key)) }
            }
            if (req.kind == ConnectionKind.GITHUB) TextButton(onClick = { openUrl(context, com.pocketagent.app.ui.screens.GITHUB_TOKEN_URL) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.create_token))
            }
            Ltr {
                OutlinedTextField(value, { value = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (req.kind == ConnectionKind.SECRET) stringResource(R.string.connect_value) else stringResource(R.string.connect_paste_key)) },
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false, imeAction = ImeAction.Done),
                    trailingIcon = { TextButton(onClick = { visible = !visible }) { Text(stringResource(if (visible) R.string.connect_hide else R.string.connect_show), fontSize = 12.sp) } })
            }
            error?.let { Text(stringResource(R.string.connect_failed, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.connect_testing), style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                PillButton(stringResource(R.string.cancel), { onDone() }, style = PillStyle.GHOST, enabled = !busy)
                Spacer(Modifier.width(8.dp))
                PillButton(stringResource(R.string.save), { submit(value, "token") }, style = PillStyle.PRIMARY, enabled = !busy && value.isNotBlank())
            }
        }
    }
}

/** Simple wrapping row (FlowRow is still experimental in this Compose version). */
@Composable
fun FlowRowCompat(content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content) { measurables, constraints ->
        val gap = 6.dp.roundToPx()
        val ps = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        var x = 0; var y = 0; var rowH = 0
        val pos = ps.map { p ->
            if (x > 0 && x + p.width > constraints.maxWidth) { x = 0; y += rowH + gap; rowH = 0 }
            val r = x to y; x += p.width + gap; rowH = maxOf(rowH, p.height); r
        }
        layout(constraints.maxWidth, y + rowH) { ps.forEachIndexed { i, p -> p.placeRelative(pos[i].first, pos[i].second) } }
    }
}

private fun copy(context: Context, text: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("code", text))
    Toast.makeText(context, context.getString(R.string.copied), Toast.LENGTH_SHORT).show()
}

/**
 * "Sign in with GitHub" through the browser (OAuth Device Flow): shows the user code with a copy button,
 * opens github.com/login/device and waits until the user approves. v1.3.3: the wait runs in the app's scope
 * ([com.pocketagent.app.git.DeviceFlowSessions], keyed by [key]), so leaving for the browser, a configuration change or
 * closing the sheet no longer loses the approval; [onToken] (app-scoped: no UI state inside) saves the token and returns
 * an error text or null, then [onSuccess] runs if this panel is still on screen.
 */
@Composable
fun DeviceFlowPanel(key: String, enabled: Boolean = true, label: String? = null, onSuccess: () -> Unit = {}, onToken: suspend (String) -> String?) {
    val context = LocalContext.current
    val sessions = PocketAgentApp.instance.agent.deviceFlows
    val states by sessions.states.collectAsStateWithLifecycle()
    val st = states[key] ?: com.pocketagent.app.git.DeviceFlowSessions.State()
    val cs = MaterialTheme.colorScheme
    LaunchedEffect(st.done) { if (st.done) { onSuccess(); sessions.cancel(key) } }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val c = st.code
        if (c == null) {
            PillButton(if (st.error != null) stringResource(R.string.try_again) else label ?: stringResource(R.string.gh_signin_browser), {
                val appCtx = context.applicationContext
                sessions.start(key, onCode = { code ->
                    android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { copy(appCtx, code.userCode); openUrl(context, code.verificationUri) } }
                }, onToken = onToken)
            }, style = PillStyle.PRIMARY, enabled = enabled && !st.running, modifier = Modifier.fillMaxWidth())
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text(stringResource(R.string.gh_device_code_hint), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Ltr {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.clip(RoundedCornerShape(10.dp)).background(cs.primary.copy(alpha = 0.12f)).padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text(c.userCode, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = 2.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(onClick = { copy(context, c.userCode) }) { Icon(painterResource(R.drawable.ic_line_copy), stringResource(R.string.copy_code), Modifier.size(20.dp)) }
                }
            }
            PillButton(stringResource(R.string.gh_open_device), { openUrl(context, c.verificationUri) }, small = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.gh_waiting), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        st.error?.let { Text("⚠ $it", color = cs.error, style = MaterialTheme.typography.bodySmall) }
    }
}
