package com.pocketagent.app.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.difflib.DiffUtils
import com.github.difflib.UnifiedDiffUtils
import com.pocketagent.app.R
import com.pocketagent.app.agent.FileChange
import com.pocketagent.app.ui.theme.CodeColors

@Composable
fun BackButton(onBack: () -> Unit) {
    GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), onBack, Modifier.padding(horizontal = 8.dp), size = 40.dp)
}

fun openUrl(context: Context, url: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
}

/** Forces left-to-right for code regardless of UI language. */
@Composable
fun Ltr(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}

@Composable
fun CodeBlock(code: String, modifier: Modifier = Modifier, maxChars: Int = 20000, bare: Boolean = false) {
    Ltr {
        Surface(color = if (bare) Color.Transparent else CodeColors.codeBg, shape = RoundedCornerShape(if (bare) 0.dp else 14.dp), modifier = modifier.fillMaxWidth()) {
            SelectionContainer {
                Text(
                    code.take(maxChars) + if (code.length > maxChars) "\n…" else "",
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)
                )
            }
        }
    }
}

@Composable
fun DiffCard(change: FileChange, status: String?, onAccept: () -> Unit, onReject: () -> Unit) {
    val lines = remember(change) {
        val a = (change.oldText ?: "").lines()
        val b = (change.newText ?: "").lines()
        val patch = DiffUtils.diff(if (change.oldText == null) emptyList() else a, if (change.kind == "delete") emptyList() else b)
        UnifiedDiffUtils.generateUnifiedDiff("a/${change.path}", "b/${change.path}", a, patch, 3).drop(2)
    }
    val adds = lines.count { it.startsWith("+") }
    val dels = lines.count { it.startsWith("-") }
    var expanded by remember { mutableStateOf(status == "pending") }
    GlassCard(Modifier.fillMaxWidth(), radius = 20.dp) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
                val label = when (change.kind) { "delete" -> stringResource(R.string.diff_delete); "write" -> if (change.oldText == null) stringResource(R.string.diff_new) else stringResource(R.string.diff_write); else -> stringResource(R.string.diff_edit) }
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp))
                Spacer(Modifier.width(6.dp))
                Ltr { Text(change.path, fontFamily = FontFamily.Monospace, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false)) }
                Spacer(Modifier.weight(1f))
                Ltr { Row { Text("+$adds", fontSize = 12.sp, color = CodeColors.addedText, fontWeight = FontWeight.SemiBold); Text("  −$dels", fontSize = 12.sp, color = CodeColors.removedText, fontWeight = FontWeight.SemiBold) } }
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                Ltr {
                    Surface(color = CodeColors.codeBg, shape = RoundedCornerShape(14.dp)) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).horizontalScroll(rememberScrollState())) {
                            val shown = lines.take(400)
                            Column(Modifier.verticalScrollSafe()) {
                                shown.forEach { l ->
                                    val (bg, fg) = when {
                                        l.startsWith("+") -> CodeColors.added to CodeColors.addedText
                                        l.startsWith("-") -> CodeColors.removed to CodeColors.removedText
                                        l.startsWith("@@") -> Color.Transparent to MaterialTheme.colorScheme.primary
                                        else -> Color.Transparent to MaterialTheme.colorScheme.onSurface
                                    }
                                    Text(l.ifEmpty { " " }, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp, color = fg,
                                        modifier = Modifier.background(bg).padding(horizontal = 6.dp))
                                }
                                if (lines.size > 400) Text("… ${lines.size - 400} more lines", fontSize = 11.sp, modifier = Modifier.padding(6.dp))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            when (status) {
                "pending" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("✓ " + stringResource(R.string.accept), onAccept, style = PillStyle.PRIMARY, small = true)
                    PillButton(stringResource(R.string.reject), onReject, small = true)
                }
                "accepted" -> Text("✓ " + stringResource(R.string.accepted), color = CodeColors.addedText, style = MaterialTheme.typography.labelMedium)
                "rejected" -> Text("✗ " + stringResource(R.string.rejected), color = CodeColors.removedText, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun Modifier.verticalScrollSafe(): Modifier = this.then(Modifier.verticalScroll(rememberScrollState()))

@Composable
fun ConfirmDialog(title: String, message: String, confirmText: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun TextInputDialog(title: String, label: String, initial: String = "", confirmText: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(v, { v = it }, label = { Text(label) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onConfirm(v.trim()) }, enabled = v.isNotBlank()) { Text(confirmText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
