package com.pocketagent.app.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.llm.Pricing
import com.pocketagent.app.ui.components.*
import java.io.File

/** Last preview address per project (kept for the app session). */
private val previewUrls = HashMap<String, String>()

/** Default address for a project's preview: its index.html when there is one, else a local dev server. */
internal fun defaultPreviewUrl(root: File): String =
    listOf("index.html", "public/index.html", "dist/index.html", "build/index.html").map { File(root, it) }.firstOrNull { it.isFile }
        ?.let { "file://" + it.absolutePath } ?: "http://localhost:8080"

/** Normalizes what the user typed in the address bar: a bare port or host:port becomes http://localhost / http://host. */
internal fun normalizePreviewUrl(input: String): String {
    val t = input.trim()
    return when {
        t.isEmpty() -> "http://localhost:8080"
        t.all { it.isDigit() } -> "http://localhost:$t"
        t.startsWith(":") && t.drop(1).all { it.isDigit() } -> "http://localhost$t"
        t.contains("://") -> t
        t.startsWith("/") -> "file://$t"
        else -> "http://$t"
    }
}

/** v1.2 web preview: the project's page or a dev server on localhost (cleartext allowed for local addresses). */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewScreen(nav: NavController, project: String) {
    val app = PocketAgentApp.instance
    val root = remember(project) { app.projects.dir(project) }
    var url by remember { mutableStateOf(previewUrls[project] ?: defaultPreviewUrl(root)) }
    var field by remember { mutableStateOf(url) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = web?.canGoBack() == true) { web?.goBack() }
    Scaffold(topBar = {
        PaTopBar(title = { Text(stringResource(R.string.preview)) }, navigationIcon = { BackButton { nav.popBackStack() } },
            actions = { IconButton(onClick = { error = null; web?.reload() }) { Icon(Icons.Default.Refresh, null) } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Ltr {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(field, { field = it }, singleLine = true, modifier = Modifier.weight(1f), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    TextButton(onClick = { url = normalizePreviewUrl(field); field = url; previewUrls[project] = url; error = null; web?.loadUrl(url) }) { Text("Go") }
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
            AndroidView(factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = true
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) { loading = true; u?.let { field = it } }
                        override fun onPageFinished(view: WebView?, u: String?) { loading = false }
                        override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, e: android.webkit.WebResourceError?) {
                            if (request?.isForMainFrame == true) error = (e?.description?.toString() ?: "error") + " — " + request.url
                        }
                    }
                    loadUrl(url)
                    web = this
                }
            }, modifier = Modifier.weight(1f).fillMaxWidth(), onRelease = { it.destroy() })
        }
    }
}

/** v1.2 usage & cost: per-provider token counters and estimated cost, plus live balance where the provider reports it. */
@Composable
fun UsageScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    val tick by app.settings.usageTick.collectAsStateWithLifecycle()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val balances = remember { mutableStateMapOf<String, String>() }
    var confirmReset by remember { mutableStateOf(false) }
    LaunchedEffect(providers) {
        providers.forEach { p ->
            val b = try { Pricing.fetchBalance(p) } catch (e: Exception) { balances[p.id] = "!" + (e.message ?: "error").take(80); null } ?: return@forEach
            balances[p.id] = (if (b.amount < settings.lowBalanceUsd || !b.available) "⚠ " else "") + String.format(java.util.Locale.US, "%.2f %s", b.amount, b.currency)
        }
    }
    Scaffold(topBar = {
        PaTopBar(title = { Text(stringResource(R.string.usage)) }, navigationIcon = { BackButton { nav.popBackStack() } },
            actions = { TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.reset)) } })
    }) { pad ->
        val rows = remember(providers, tick) { providers.map { it to app.settings.usage(it.id) } }
        val total = rows.sumOf { it.second.third }
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(stringResource(R.string.usage_total, Pricing.format(total / 1_000_000.0)), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.usage_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (rows.isEmpty()) item { Text(stringResource(R.string.usage_none)) }
            items(rows, key = { it.first.id }) { (p, u) ->
                val bal = balances[p.id]
                val low = bal?.startsWith("⚠") == true
                Card(Modifier.fillMaxWidth(), colors = if (low) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer) else CardDefaults.cardColors()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold)
                        Ltr { Text("↑ ${u.first} · ↓ ${u.second} tokens · ${Pricing.format(u.third / 1_000_000.0)}", fontSize = 13.sp, fontFamily = FontFamily.Monospace) }
                        if (bal != null && !bal.startsWith("!")) Ltr { Text(stringResource(R.string.usage_balance, bal), fontSize = 13.sp) }
                        if (low) Text(stringResource(R.string.usage_low_balance), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(stringResource(R.string.reset)) }, text = { Text(stringResource(R.string.usage_reset_msg)) },
        confirmButton = { TextButton(onClick = { confirmReset = false; app.settings.resetUsage() }) { Text(stringResource(R.string.reset)) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel)) } })
}
