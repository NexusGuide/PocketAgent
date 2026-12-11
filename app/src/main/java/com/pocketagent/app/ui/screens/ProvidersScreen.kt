package com.pocketagent.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.llm.LlmClients
import com.pocketagent.app.llm.ProviderConfig
import com.pocketagent.app.llm.ProviderType
import com.pocketagent.app.ui.Routes
import com.pocketagent.app.ui.components.*
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvidersScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val providers by app.secure.providers.collectAsStateWithLifecycle()
    Scaffold(
        topBar = { PaTopBar(title = { Text(stringResource(R.string.providers)) }, navigationIcon = { BackButton { nav.popBackStack() } }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { nav.navigate(Routes.provider("new")) }, icon = { Icon(Icons.Default.Add, null) }, text = { Text(stringResource(R.string.add_provider)) }) }
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.keys_encrypted), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (providers.isEmpty()) item { Text(stringResource(R.string.no_providers), modifier = Modifier.padding(8.dp)) }
            items(providers, key = { it.id }) { p ->
                Card(onClick = { nav.navigate(Routes.provider(p.id)) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Ltr { Text("${p.type.label} · ${p.model}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderEditScreen(nav: NavController, id: String) {
    val app = PocketAgentApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val existing = remember(id) { app.secure.provider(id) }
    var type by remember { mutableStateOf(existing?.type ?: id.removePrefix("new:").let { t -> ProviderType.entries.firstOrNull { it.name == t } } ?: ProviderType.OPENAI) }
    var name by remember { mutableStateOf(existing?.name ?: type.label) }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl ?: type.defaultBaseUrl) }
    var apiKey by remember { mutableStateOf(existing?.apiKey ?: "") }
    var model by remember { mutableStateOf(existing?.model ?: type.defaultModel) }
    var models by remember { mutableStateOf(existing?.models ?: emptyList()) }
    var showKey by remember { mutableStateOf(false) }
    var typeMenu by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var fetchMsg by remember { mutableStateOf<String?>(null) }
    var modelFilter by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    fun current() = ProviderConfig(existing?.id ?: UUID.randomUUID().toString(), type, name.trim().ifBlank { type.label }, baseUrl.trim(), apiKey.trim(), model.trim(), models)

    Scaffold(topBar = {
        PaTopBar(title = { Text(stringResource(if (existing == null) R.string.add_provider else R.string.edit_provider)) }, navigationIcon = { BackButton { nav.popBackStack() } },
            actions = {
                if (existing != null) TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ExposedDropdownMenuBox(typeMenu, { typeMenu = it }) {
                OutlinedTextField(type.label, {}, readOnly = true, label = { Text(stringResource(R.string.provider_type)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(typeMenu) }, modifier = Modifier.menuAnchor().fillMaxWidth())
                ExposedDropdownMenu(typeMenu, { typeMenu = false }) {
                    ProviderType.entries.forEach { t ->
                        DropdownMenuItem(text = { Text(t.label) }, onClick = {
                            if (name.isBlank() || name == type.label) name = t.label
                            if (baseUrl.isBlank() || baseUrl == type.defaultBaseUrl) baseUrl = t.defaultBaseUrl
                            if (model.isBlank() || model == type.defaultModel) model = t.defaultModel
                            type = t; models = emptyList(); typeMenu = false
                        })
                    }
                }
            }
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Ltr {
                OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text(stringResource(R.string.base_url)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    // v1.3.4 (SEC-07/08): plain http:// is fine on the LAN (Ollama, LM Studio) but warned about for public hosts
                    isError = com.pocketagent.app.util.NetGuard.cleartextToPublic(baseUrl),
                    supportingText = { if (com.pocketagent.app.util.NetGuard.cleartextToPublic(baseUrl)) Text(stringResource(R.string.cleartext_warning))
                        else if (type == ProviderType.CUSTOM) Text("Ollama: http://<ip>:11434/v1 · LM Studio: http://<ip>:1234/v1") })
            }
            Ltr {
                OutlinedTextField(apiKey, { apiKey = it }, label = { Text(stringResource(R.string.api_key)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "hide" else "show") } })
            }
            if (type.keyUrl.isNotEmpty()) TextButton(onClick = { openUrl(context, type.keyUrl) }) { Text(stringResource(R.string.get_api_key)) }
            Ltr {
                OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = !fetching, onClick = {
                    scope.launch {
                        fetching = true; fetchMsg = null
                        try {
                            models = LlmClients.forProvider(current()).listModels()
                            fetchMsg = context.getString(R.string.models_fetched, models.size)
                        } catch (e: Exception) { fetchMsg = "⚠ " + (e.message ?: e.javaClass.simpleName) }
                        fetching = false
                    }
                }) { Text(stringResource(R.string.fetch_models)) }
                Spacer(Modifier.width(8.dp))
                if (fetching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            fetchMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (models.isNotEmpty()) {
                OutlinedTextField(modelFilter, { modelFilter = it }, label = { Text(stringResource(R.string.filter_models)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(8.dp)) {
                        models.filter { modelFilter.isBlank() || it.contains(modelFilter, true) }.take(150).forEach { m ->
                            Ltr {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(m == model, { model = m })
                                    Text(m, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { app.secure.saveProvider(current()); nav.popBackStack() }, enabled = baseUrl.isNotBlank() && model.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.save))
            }
        }
    }
    if (confirmDelete && existing != null) ConfirmDialog(stringResource(R.string.delete), existing.name, stringResource(R.string.delete),
        onConfirm = { app.secure.deleteProvider(existing.id); confirmDelete = false; nav.popBackStack() }, onDismiss = { confirmDelete = false })
}
