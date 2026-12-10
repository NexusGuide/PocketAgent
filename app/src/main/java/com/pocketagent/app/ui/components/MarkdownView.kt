package com.pocketagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.app.R
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import com.pocketagent.app.ui.theme.forContent
import com.pocketagent.app.util.Bidi
import com.pocketagent.app.util.Markdown

@Composable
fun inlineAnnotated(src: String): AnnotatedString {
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    return remember(src, linkColor, codeBg) {
        val inl = Markdown.inline(src)
        buildAnnotatedString {
            append(inl.text)
            inl.spans.forEach { s ->
                val st = when (s.style) {
                    Markdown.Style.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    Markdown.Style.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                    Markdown.Style.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, fontSize = 13.sp)
                    Markdown.Style.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    Markdown.Style.LINK -> SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                }
                if (s.end > s.start) addStyle(st, s.start, s.end)
                if (s.style == Markdown.Style.LINK && s.url != null && s.end > s.start) addStringAnnotation("URL", s.url, s.start, s.end)
            }
        }
    }
}

@Composable
fun MdInline(src: String, style: TextStyle = MaterialTheme.typography.bodyMedium, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val text = inlineAnnotated(src)
    val st = style.forContent(src).copy(textDirection = TextDirection.Content, color = if (style.color == androidx.compose.ui.graphics.Color.Unspecified) MaterialTheme.colorScheme.onSurface else style.color)
    ClickableText(text, style = st, modifier = modifier) { off ->
        text.getStringAnnotations("URL", off, off).firstOrNull()?.let { openUrl(context, it.item) }
    }
}

/**
 * Markdown renderer for chat: headings, paragraphs, bold/italic/code/strike/links, lists (incl. task lists),
 * quotes, tables, rules and fenced code blocks with Copy and (optionally) Apply.
 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, onApply: ((code: String, path: String?) -> Unit)? = null) {
    val blocks = remember(text) { Markdown.parse(text) }
    val uiRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    SelectionContainer {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            blocks.forEach { b ->
                when (b) {
                    is Markdown.Block.Heading -> MdInline(b.text, when (b.level) {
                        1 -> MaterialTheme.typography.titleLarge; 2 -> MaterialTheme.typography.titleMedium; else -> MaterialTheme.typography.titleSmall
                    }.copy(fontWeight = FontWeight.Bold))
                    is Markdown.Block.Paragraph -> MdInline(b.text)
                    is Markdown.Block.Code -> CodeCard(b, onApply)
                    is Markdown.Block.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        var n = 0
                        b.items.forEach { it0 ->
                            n++
                            // Each item follows its own text direction: bullets/numbers sit on the right of Persian items,
                            // on the left of English ones, whatever the UI language is.
                            val rtl = Bidi.isRtl(it0.text) ?: uiRtl
                            val st = MaterialTheme.typography.bodyMedium.forContent(it0.text)
                            WithDirection(rtl) {
                                Row(Modifier.fillMaxWidth().padding(start = (it0.depth * 16).dp)) {
                                    val marker = Bidi.listMarker(it0.ordered, if (it0.number > 0) it0.number else n, it0.depth, it0.checked, rtl && Bidi.hasRtl(it0.text))
                                    Text(marker, style = st.copy(textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr, textAlign = TextAlign.Center,
                                        fontWeight = if (it0.ordered) FontWeight.Medium else FontWeight.Normal),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    MdInline(it0.text, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    is Markdown.Block.Quote -> WithDirection(Bidi.isRtl(b.text) ?: uiRtl) {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)))
                            Spacer(Modifier.width(10.dp))
                            MdInline(b.text, MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant))
                        }
                    }
                    is Markdown.Block.Table -> Box(Modifier.horizontalScroll(rememberScrollState())) {
                        Column(Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))) {
                            val cols = maxOf(b.header.size, b.rows.maxOfOrNull { it.size } ?: 0)
                            (listOf(b.header) + b.rows).forEachIndexed { ri, row ->
                                Row(if (ri == 0) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier) {
                                    for (ci in 0 until cols) {
                                        Box(Modifier.width(140.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).padding(6.dp)) {
                                            MdInline(row.getOrElse(ci) { "" }, MaterialTheme.typography.bodySmall.copy(fontWeight = if (ri == 0) FontWeight.Bold else FontWeight.Normal))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Markdown.Block.Rule -> HorizontalDivider()
                }
            }
        }
    }
}

/** Lays out [content] in the given direction (used per paragraph/list item for mixed Persian/English text). */
@Composable
fun WithDirection(rtl: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content)
}

@Composable
private fun CodeCard(b: Markdown.Block.Code, onApply: ((String, String?) -> Unit)?) {
    val clip = LocalClipboardManager.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1400); copied = false } }
    val g = com.pocketagent.app.ui.theme.LocalGlass.current
    Ltr {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(com.pocketagent.app.ui.theme.CodeColors.codeBg).border(1.dp, g.stroke, RoundedCornerShape(16.dp))) {
            Row(Modifier.fillMaxWidth().background(g.card).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(listOfNotNull(b.lang.ifBlank { null }, Markdown.codePath(b)).joinToString(" · ").ifBlank { "code" }, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { clip.setText(AnnotatedString(b.code)); copied = true; haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) },
                    contentPadding = PaddingValues(horizontal = 8.dp)) { Text(if (copied) "✓ " + stringResource(R.string.copied) else stringResource(R.string.copy), fontSize = 12.sp) }
                if (onApply != null) TextButton(onClick = { onApply(b.code, Markdown.codePath(b)) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("▶ " + stringResource(R.string.apply), fontSize = 12.sp) }
            }
            CodeBlock(b.code, bare = true)
        }
    }
}
