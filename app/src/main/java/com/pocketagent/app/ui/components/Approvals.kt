package com.pocketagent.app.ui.components

import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.ConfirmRequest
import com.pocketagent.app.util.CommandSummary
import com.pocketagent.app.util.Risk
import com.pocketagent.app.ui.theme.LocalGlass
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import java.io.File
import java.util.Locale

/**
 * v1.2 hotfix: a Persian conversation in an English-language app shows its run lines, cards and buttons in Persian
 * (right-to-left, Persian digits) — the same rule the composer hint already follows.
 */
@Composable
fun PersianIf(on: Boolean, content: @Composable () -> Unit) {
    if (!on) { content(); return }
    val ctx = LocalContext.current
    val cfg = LocalConfiguration.current
    val fa = remember(cfg) { Configuration(cfg).apply { setLocale(Locale("fa")); setLayoutDirection(Locale("fa")) } }
    val faCtx = remember(ctx, fa) {
        val res = ctx.createConfigurationContext(fa).resources
        object : ContextWrapper(ctx) { override fun getResources() = res }
    }
    CompositionLocalProvider(LocalConfiguration provides fa, LocalContext provides faCtx, LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
}

@Composable
private fun confirmTitle(title: String): String = when (title) {
    "run_command" -> stringResource(R.string.confirm_run_command)
    "run_diagnostics" -> stringResource(R.string.confirm_run_diagnostics)
    "install_package" -> stringResource(R.string.confirm_install_package)
    "git push" -> stringResource(R.string.confirm_git_push)
    "Pull Request" -> stringResource(R.string.confirm_pr)
    "http_request" -> stringResource(R.string.confirm_http)
    else -> title.ifBlank { stringResource(R.string.confirm_generic) }
}

@Composable
private fun RiskChip(r: Risk) {
    val (label, color) = when (r) {
        Risk.READ_ONLY -> stringResource(R.string.risk_read_only) to Color(0xFF3DDC97)
        Risk.CHANGES_FILES -> stringResource(R.string.risk_changes_files) to Color(0xFFE0A030)
        Risk.NETWORK -> stringResource(R.string.risk_network) to Color(0xFF5AA9FF)
        Risk.DELETES -> stringResource(R.string.risk_deletes) to MaterialTheme.colorScheme.error
    }
    Box(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.16f)).padding(horizontal = 9.dp, vertical = 3.dp)) {
        Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * Compact approval card (part-4 style) in the chat's language: what will happen in plain words (the model's
 * `explanation`, or a local explanation of the command as a short list), colored risk chips, and the raw command hidden
 * behind «نمایش دستور» (monospace, sideways scroll). Buttons «اجرا» / «لغو» and «همیشه برای این پروژه».
 */
@Composable
fun ConfirmRequestCard(c: ConfirmRequest, modifier: Modifier = Modifier) {
    val app = PocketAgentApp.instance
    val fa = uiLang() == com.pocketagent.app.util.UiLang.FA
    val isCmd = c.command != null
    var open by remember(c) { mutableStateOf(false) }
    val g = LocalGlass.current
    val localParts = remember(c, fa) { c.command?.let { CommandSummary.parts(it, fa) } ?: emptyList() }
    val risks = remember(c, localParts) {
        if (!isCmd) listOfNotNull(c.risk)
        else (CommandSummary.risks(localParts) + listOfNotNull(c.risk)).let { s -> if (s.size > 1) s - Risk.READ_ONLY else s }.sortedBy { it.ordinal }
    }
    val details = if (isCmd) c.command!! else com.pocketagent.app.util.ConfirmParts.why(c.message).second
    GlassCard(modifier.fillMaxWidth(), radius = 18.dp) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (isCmd) "›_" else "!", color = g.accent.primary, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                Spacer(Modifier.width(8.dp))
                Text(confirmTitle(c.title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (isCmd && c.engine != null) Ltr {
                    Text(c.engine + (c.cwd?.takeIf { it != "." }?.let { " · $it" } ?: ""), fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.outline, maxLines = 1)
                }
            }
            when {
                !c.explanation.isNullOrBlank() -> Text(c.explanation, style = MaterialTheme.typography.bodyMedium.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Content))
                isCmd -> {
                    // no explanation from the model: explain the command locally
                    Text(stringResource(R.string.approve_steps), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    CommandSummary.bullets(c.command!!, fa).forEach { b -> Text("•  $b", style = MaterialTheme.typography.bodyMedium) }
                }
            }
            if (risks.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { risks.forEach { RiskChip(it) } }
            if (details.isNotBlank()) {
                Text((if (open) "▾ " else "▸ ") + stringResource(if (open) R.string.approve_hide_cmd else R.string.approve_show_cmd),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 2.dp, horizontal = 2.dp))
                AnimatedVisibility(open) { Box(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) { CodeBlock(details, maxChars = 8000) } }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(if (isCmd) R.string.approve_run else R.string.approve_ok), { app.agent.answerConfirm(true) }, style = PillStyle.PRIMARY, small = true)
                PillButton(stringResource(R.string.cancel), { app.agent.answerConfirm(false) }, style = PillStyle.GHOST, small = true)
                Spacer(Modifier.weight(1f))
                if (isCmd && c.project != null) TextButton(onClick = { app.agent.alwaysRunCommands(c.project) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text(stringResource(R.string.approve_always), fontSize = 12.sp)
                }
            }
        }
    }
}

/** Shown once after a crash: the saved report can be copied or shared with us. */
@Composable
fun CrashNotice(file: File, onDone: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val text = remember(file) { runCatching { file.readText() }.getOrDefault("") }
    PersianIf(true) {
        Dialog(onDismissRequest = onDone) {
            GlassCard(Modifier.fillMaxWidth(), radius = 22.dp) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.crash_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.crash_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) { CodeBlock(text.take(4000), maxChars = 4000) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton(stringResource(R.string.crash_share), {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Pocket Agent crash " + file.name).putExtra(Intent.EXTRA_TEXT, text)
                            runCatching { context.startActivity(Intent.createChooser(send, null)) }
                            onDone()
                        }, style = PillStyle.PRIMARY, small = true)
                        PillButton(stringResource(R.string.crash_copy), {
                            clipboard.setText(AnnotatedString(text)); Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show(); onDone()
                        }, small = true)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onDone) { Text(stringResource(R.string.crash_close)) }
                    }
                }
            }
        }
    }
}
