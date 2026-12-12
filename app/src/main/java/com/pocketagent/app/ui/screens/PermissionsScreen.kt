package com.pocketagent.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.components.*
import com.pocketagent.app.util.PermKind
import com.pocketagent.app.util.PermMode
import com.pocketagent.app.util.PermPolicy

/** Settings label of a permission kind. */
@Composable
fun permKindLabel(k: PermKind): String = stringResource(when (k) {
    PermKind.READ -> R.string.perm_kind_read
    PermKind.EDIT -> R.string.perm_kind_edit
    PermKind.COMMAND -> R.string.perm_kind_command
    PermKind.NETWORK -> R.string.perm_kind_network
    PermKind.INSTALL -> R.string.perm_kind_install
    PermKind.DELETE -> R.string.perm_kind_delete
    PermKind.PUSH -> R.string.perm_kind_push
    PermKind.SENSITIVE -> R.string.perm_kind_sensitive
})

@Composable
private fun permKindDesc(k: PermKind): String? = when (k) {
    PermKind.EDIT -> stringResource(R.string.perm_kind_edit_desc)
    PermKind.COMMAND -> stringResource(R.string.perm_kind_command_desc)
    PermKind.NETWORK -> stringResource(R.string.perm_kind_network_desc)
    PermKind.INSTALL -> stringResource(R.string.perm_kind_install_desc)
    PermKind.DELETE -> stringResource(R.string.perm_kind_delete_desc)
    PermKind.PUSH -> stringResource(R.string.perm_kind_push_desc)
    else -> null
}

/** v1.3.3: Settings → Permissions — Auto (recommended) / Ask for everything / Full auto, plus per-kind switches for Auto. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(nav: NavController) {
    val app = PocketAgentApp.instance
    val s by app.settings.state.collectAsStateWithLifecycle()
    val mode = PermMode.of(s.permMode)
    val auto = PermPolicy.decode(s.permAuto)
    val cs = MaterialTheme.colorScheme
    Scaffold(topBar = { PaTopBar(title = { Text(stringResource(R.string.permissions)) }, navigationIcon = { BackButton { nav.popBackStack() } }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionLabel(stringResource(R.string.perm_mode_title))
            GlassCard(Modifier.fillMaxWidth()) {
                listOf(
                    Triple(PermMode.AUTO, R.string.perm_mode_auto, R.string.perm_mode_auto_desc),
                    Triple(PermMode.ASK_ALL, R.string.perm_mode_ask, R.string.perm_mode_ask_desc),
                    Triple(PermMode.FULL_AUTO, R.string.perm_mode_full, R.string.perm_mode_full_desc),
                ).forEachIndexed { i, (m, t, d) ->
                    if (i > 0) GroupDivider()
                    Row(Modifier.fillMaxWidth().clickable { app.settings.update { it.copy(permMode = m.key) } }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = mode == m, onClick = { app.settings.update { it.copy(permMode = m.key) } })
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(t), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(d), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                    }
                }
            }
            if (mode == PermMode.FULL_AUTO) Text(stringResource(R.string.perm_full_warning), style = MaterialTheme.typography.bodySmall, color = cs.error,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.error.copy(alpha = 0.08f)).padding(12.dp))
            if (mode == PermMode.AUTO) {
                SectionLabel(stringResource(R.string.perm_auto_title))
                GlassCard(Modifier.fillMaxWidth()) {
                    PermKind.TOGGLES.forEachIndexed { i, k ->
                        if (i > 0) GroupDivider()
                        SwitchRow(permKindLabel(k), permKindDesc(k), k in auto) { v ->
                            app.settings.update { st ->
                                val cur = PermPolicy.decode(st.permAuto)
                                st.copy(permAuto = PermPolicy.encode(if (v) cur + k else cur - k))
                            }
                        }
                    }
                }
                Text(stringResource(R.string.perm_always_ask_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            // v1.4 batch 2: agent-written skills (independent of the mode above; default off)
            SectionLabel(stringResource(R.string.perm_skills_title))
            GlassCard(Modifier.fillMaxWidth()) {
                SwitchRow(stringResource(R.string.perm_ask_skills), stringResource(R.string.perm_ask_skills_desc), s.askBeforeSkills) { v ->
                    app.settings.update { it.copy(askBeforeSkills = v) }
                }
            }
            Text(stringResource(R.string.perm_undo_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
        }
    }
}
