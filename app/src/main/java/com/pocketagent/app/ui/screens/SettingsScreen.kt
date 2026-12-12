package com.pocketagent.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.BuildConfig
import com.pocketagent.app.MainActivity
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.ui.components.BackButton
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedSettingsScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val s by app.settings.state.collectAsStateWithLifecycle()
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    var pickAc by remember { mutableStateOf(false) }
    var pickFb by remember { mutableStateOf(false) }
    var pickEmb by remember { mutableStateOf(false) }
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.agent_editor)) }, navigationIcon = { BackButton { nav.popBackStack() } }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Section(stringResource(R.string.agent))
            // v1.3.3: approvals moved to Settings → Permissions
            NavRow(stringResource(R.string.perm_settings_link)) { nav.navigate("permissions") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.step_details))
                    Text(stringResource(R.string.step_details_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(s.stepDetails, { v -> app.settings.update { it.copy(stepDetails = v) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.show_msg_tokens))
                    Text(stringResource(R.string.show_msg_tokens_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(s.showMsgTokens, { v -> app.settings.update { it.copy(showMsgTokens = v) } })
            }
            // v1.4 batch 3: automatic review after each Agent task that changed files (default off)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.auto_review))
                    Text(stringResource(R.string.auto_review_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(s.autoReview, { v -> app.settings.update { it.copy(autoReview = v) } })
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.max_steps) + ": " + s.maxSteps)
            Text(stringResource(R.string.max_steps_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(s.maxSteps.toFloat(), { v -> app.settings.update { it.copy(maxSteps = (v / 5).roundToInt() * 5) } }, valueRange = 10f..200f, steps = 37)
            Text(stringResource(R.string.context_limit) + ": " + fmtTokens(s.contextTokens.toLong()))
            Text(stringResource(R.string.context_limit_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(s.contextTokens.toFloat(), { v -> app.settings.update { it.copy(contextTokens = (v / 4000).roundToInt() * 4000) } }, valueRange = 8000f..200000f)

            Section(stringResource(R.string.settings_network))
            Text(stringResource(R.string.settings_network_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.settings_connect_timeout) + ": " + s.netConnectTimeout)
            Slider(s.netConnectTimeout.toFloat(), { v -> app.settings.update { it.copy(netConnectTimeout = (v / 5).roundToInt() * 5) }; com.pocketagent.app.llm.Http.configure(app.settings.state.value.netConnectTimeout, app.settings.state.value.netReadTimeout) }, valueRange = 5f..60f)
            Text(stringResource(R.string.settings_read_timeout) + ": " + s.netReadTimeout)
            Slider(s.netReadTimeout.toFloat(), { v -> app.settings.update { it.copy(netReadTimeout = (v / 15).roundToInt() * 15) }; com.pocketagent.app.llm.Http.configure(app.settings.state.value.netConnectTimeout, app.settings.state.value.netReadTimeout) }, valueRange = 30f..600f)

            Section(stringResource(R.string.fallback_model))
            Text(stringResource(R.string.fallback_model_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickFb = true }, modifier = Modifier.weight(1f)) {
                    Text(providers.firstOrNull { it.id == s.fallbackProvider }?.name?.let { "$it · ${s.fallbackModel}" } ?: stringResource(R.string.none))
                }
                if (s.fallbackProvider.isNotBlank()) TextButton(onClick = { app.settings.update { it.copy(fallbackProvider = "", fallbackModel = "") } }) { Text(stringResource(R.string.clear)) }
            }

            Section(stringResource(R.string.editor))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.fim_autocomplete))
                    Text(stringResource(R.string.fim_autocomplete_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(s.fimAutocomplete, { v -> app.settings.update { it.copy(fimAutocomplete = v) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ai_autocomplete))
                    Text(stringResource(R.string.ai_autocomplete_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(s.autocomplete, { v -> app.settings.update { it.copy(autocomplete = v) } })
            }
            OutlinedButton(onClick = { pickAc = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.autocomplete_model) + ": " + (providers.firstOrNull { it.id == s.autocompleteProvider }?.name?.let { "$it · ${s.autocompleteModel}" } ?: stringResource(R.string.default_model)))
            }

            Section(stringResource(R.string.codebase_index))
            Text(stringResource(R.string.codebase_index_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickEmb = true }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.embeddings_model) + ": " + (providers.firstOrNull { it.id == s.embedProvider }?.name?.let { "$it · ${s.embedModel}" } ?: stringResource(R.string.keyword_only)))
                }
                if (s.embedProvider.isNotBlank()) TextButton(onClick = { app.settings.update { it.copy(embedProvider = "", embedModel = "") } }) { Text(stringResource(R.string.clear)) }
            }
            // v1.3.4 (SEC-18): embeddings upload the project's text
            if (s.embedProvider.isNotBlank()) Text(stringResource(R.string.embed_upload_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

            Section(stringResource(R.string.integrations))
            NavRow("▶ " + stringResource(R.string.execution)) { nav.navigate("execution") }
            NavRow("🔌 " + stringResource(R.string.mcp_servers)) { nav.navigate("mcp") }
            NavRow("📚 " + stringResource(R.string.skills)) { nav.navigate("skills") }
            NavRow("🧠 " + stringResource(R.string.memory) + " (" + stringResource(R.string.global) + ")") { nav.navigate("memory") }
            NavRow("📏 " + stringResource(R.string.rules)) { nav.navigate("rules") }
            NavRow("🔑 " + stringResource(R.string.secrets)) { nav.navigate("secrets") }
            NavRow("⏱ " + stringResource(R.string.background_tasks)) { nav.navigate("tasks") }

            Section(stringResource(R.string.git_identity))
            OutlinedTextField(s.gitAuthorName, { v -> app.settings.update { it.copy(gitAuthorName = v) } }, label = { Text(stringResource(R.string.git_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(s.gitAuthorEmail, { v -> app.settings.update { it.copy(gitAuthorEmail = v) } }, label = { Text(stringResource(R.string.git_email)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Section(stringResource(R.string.about))
            Text(stringResource(R.string.app_name) + " v" + BuildConfig.VERSION_NAME)
            Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            NavRow("🐞 " + stringResource(R.string.crash_logs) + " (" + (app.crashDir.listFiles()?.size ?: 0) + ")") { nav.navigate("crashes") }
            Spacer(Modifier.height(32.dp))
        }
    }
    if (pickAc) ModelPickerDialog(s.autocompleteProvider, s.autocompleteModel, onDismiss = { pickAc = false }) { pid, m ->
        pickAc = false; app.settings.update { it.copy(autocompleteProvider = pid, autocompleteModel = m) }
    }
    if (pickFb) ModelPickerDialog(s.fallbackProvider, s.fallbackModel, onDismiss = { pickFb = false }) { pid, m ->
        pickFb = false; app.settings.update { it.copy(fallbackProvider = pid, fallbackModel = m) }
    }
    if (pickEmb) ModelPickerDialog(s.embedProvider, s.embedModel.ifBlank { "text-embedding-3-small" }, onDismiss = { pickEmb = false }) { pid, m ->
        pickEmb = false; app.settings.update { it.copy(embedProvider = pid, embedModel = m) }
    }
}

@Composable
private fun NavRow(label: String, onClick: () -> Unit) {
    Text(label, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp))
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(10.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick); Text(label)
    }
}


/** Settings → Background: battery optimization, Xiaomi Autostart, notifications. */
@Composable
fun BackgroundScreen(nav: NavController) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        GlassHeader(stringResource(R.string.background_work), onBack = { nav.popBackStack() })
        Column(Modifier.padding(horizontal = 16.dp)) { BackgroundSettingsContent() }
        Spacer(Modifier.height(24.dp))
    }
}
