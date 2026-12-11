package com.pocketagent.app.ui.components

import android.os.Build
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.app.R
import com.pocketagent.app.ui.theme.LocalGlass
import kotlin.math.cos
import kotlin.math.sin

// ============================================================ background

/**
 * Soft animated mesh: three accent blobs drift slowly over an ink (or porcelain) gradient.
 * On API 31+ the blobs are blurred with RenderEffect (Modifier.blur); older devices use the radial falloff alone.
 */
@Composable
private fun meshPhase(): Float {
    val t = rememberInfiniteTransition(label = "mesh")
    val phase by t.animateFloat(0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(28_000, easing = LinearEasing)), label = "phase")
    return phase
}

/** Battery saver on, or the system's animator duration scale set to 0 (Developer options / accessibility). */
fun reducedMotion(ctx: android.content.Context): Boolean {
    val saver = runCatching { (ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isPowerSaveMode }.getOrDefault(false)
    val scale = runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
    return saver || scale == 0f
}

@Composable
fun AppBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val g = LocalGlass.current
    // v1.3.4 (UI-02): a still background (no endless redraw, no blur) in battery saver or with animations turned off
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val still = androidx.compose.runtime.remember { reducedMotion(ctx) }
    val phase = if (still) 0.6f else meshPhase()
    Box(modifier.fillMaxSize().background(Brush.verticalGradient(listOf(g.bgTop, g.bgBottom)))) {
        Box(Modifier.fillMaxSize().then(if (Build.VERSION.SDK_INT >= 31 && !still) Modifier.blur(72.dp) else Modifier).drawBehind {
            val w = size.width; val h = size.height; val r = maxOf(w, h)
            fun blob(c: Color, cx: Float, cy: Float, rad: Float) = drawCircle(Brush.radialGradient(listOf(c, c.copy(alpha = 0f)), Offset(cx, cy), rad), rad, Offset(cx, cy))
            blob(g.blobA, w * (0.18f + 0.10f * cos(phase)), h * (0.10f + 0.05f * sin(phase)), r * 0.55f)
            blob(g.blobB, w * (0.92f + 0.08f * sin(phase * 1.3f)), h * (0.38f + 0.07f * cos(phase)), r * 0.48f)
            blob(g.blobC, w * (0.35f + 0.12f * sin(phase)), h * (0.95f + 0.04f * cos(phase * 0.7f)), r * 0.50f)
        })
        content()
    }
}

// ============================================================ surfaces

@Composable
fun GlassCard(modifier: Modifier = Modifier, radius: Dp = 20.dp, onClick: (() -> Unit)? = null, padding: PaddingValues = PaddingValues(0.dp), content: @Composable ColumnScope.() -> Unit) {
    val g = LocalGlass.current
    val shape = RoundedCornerShape(radius)
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) 0.985f else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "press")
    val haptic = LocalHapticFeedback.current
    Column(
        modifier.scale(sc).clip(shape).background(g.card).border(1.dp, g.stroke, shape)
            .then(if (onClick != null) Modifier.clickable(src, LocalIndication.current) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() } else Modifier)
            .padding(padding),
        content = content,
    )
}

/** Grouped settings card: rows separated by inset hairlines. */
@Composable
fun GlassGroup(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        if (title != null) Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp, top = 4.dp))
        GlassCard(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun GroupDivider() { HorizontalDivider(Modifier.padding(start = 58.dp, end = 16.dp), thickness = 0.8.dp, color = LocalGlass.current.divider) }

/** Leading icon tile (tinted rounded square). */
@Composable
fun IconTile(icon: ImageVector? = null, painter: Painter? = null, emoji: String? = null, tint: Color = MaterialTheme.colorScheme.primary, size: Dp = 36.dp, brand: Boolean = false) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.32f)).background(if (brand) Color.White.copy(alpha = if (LocalGlass.current.dark) 0.92f else 1f) else tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center) {
        when {
            painter != null && brand -> Image(painter, null, Modifier.size(size * 0.62f))
            painter != null -> Icon(painter, null, tint = tint, modifier = Modifier.size(size * 0.55f))
            icon != null -> Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.56f))
            emoji != null -> Text(emoji, fontSize = (size.value * 0.48f).sp)
        }
    }
}

@Composable
fun SettingRow(title: String, subtitle: String? = null, icon: ImageVector? = null, painter: Painter? = null, emoji: String? = null, tint: Color = MaterialTheme.colorScheme.primary,
               brand: Boolean = false, onClick: (() -> Unit)? = null, value: String? = null, trailing: (@Composable () -> Unit)? = { Chevron() }) {
    val haptic = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() } else Modifier)
        .padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null || painter != null || emoji != null) { IconTile(icon, painter, emoji, tint, size = 32.dp, brand = brand); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp))
        }
        if (trailing != null) { Spacer(Modifier.width(6.dp)); trailing() }
    }
}

@Composable
fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, icon: ImageVector? = null, emoji: String? = null, onChange: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    SettingRow(title, subtitle, icon = icon, emoji = emoji, onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onChange(!checked) }) {
        Switch(checked, { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onChange(it) })
    }
}

// ============================================================ pills

enum class PillStyle { PRIMARY, TONAL, GHOST, DANGER }

@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, style: PillStyle = PillStyle.TONAL, enabled: Boolean = true,
               icon: ImageVector? = null, small: Boolean = false) {
    val g = LocalGlass.current
    val cs = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) 0.95f else 1f, label = "pill")
    val bg: Brush = when (style) {
        PillStyle.PRIMARY -> Brush.horizontalGradient(listOf(cs.primary, if (g.dark) g.accent.secondary.copy(alpha = 0.95f) else cs.primary))
        PillStyle.TONAL -> SolidColor(g.cardStrong)
        PillStyle.GHOST -> SolidColor(Color.Transparent)
        PillStyle.DANGER -> SolidColor(cs.error.copy(alpha = 0.16f))
    }
    val fg = when (style) { PillStyle.PRIMARY -> cs.onPrimary; PillStyle.DANGER -> cs.error; else -> cs.onSurface }
    Row(modifier.scale(sc).clip(CircleShape).background(bg).then(if (style == PillStyle.GHOST || style == PillStyle.TONAL) Modifier.border(1.dp, g.stroke, CircleShape) else Modifier)
        .clickable(src, LocalIndication.current, enabled = enabled) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() }
        .padding(horizontal = if (small) 12.dp else 16.dp, vertical = if (small) 5.dp else 9.dp)
        .then(if (!enabled) Modifier.background(Color.Transparent) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) { Icon(icon, null, tint = fg.copy(alpha = if (enabled) 1f else 0.4f), modifier = Modifier.size(if (small) 15.dp else 17.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, color = fg.copy(alpha = if (enabled) 1f else 0.4f), style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Animated segmented control (sliding thumb). */
@Composable
fun SegmentedPill(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    val haptic = LocalHapticFeedback.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val segW = if (options.isEmpty()) 0.dp else with(density) { (size.width / options.size).toDp() }
    val offset by animateDpAsState(segW * selected, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow), label = "seg")
    Box(modifier.clip(CircleShape).background(g.cardStrong).border(1.dp, g.stroke, CircleShape).padding(4.dp).onSizeChanged { size = it }) {
        if (size.width > 0) Box(Modifier.offsetStart(offset).width(segW).height(with(density) { size.height.toDp() } - 8.dp)
            .clip(CircleShape).background(if (g.dark) Color.White.copy(alpha = 0.92f) else Color(0xFF15161E)))
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, o ->
                val sel = i == selected
                val c by animateColorAsState(if (sel) (if (g.dark) Color(0xFF111219) else Color.White) else MaterialTheme.colorScheme.onSurface, label = "segc")
                Box(Modifier.weight(1f).clip(CircleShape).clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(i) }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(o, color = c, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Modifier.offsetStart(x: Dp): Modifier = this.then(Modifier.padding(start = x.coerceAtLeast(0.dp)))

/** Floating search pill (bottom of lists). */
@Composable
fun SearchPill(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    Row(modifier.shadow8().clip(CircleShape).background(if (g.dark) Color(0xF01B1D29) else Color(0xF7FFFFFF)).border(1.dp, g.stroke, CircleShape)
        .padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            BasicTextField(value, onChange, singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
        }
        AnimatedVisibility(value.isNotEmpty()) { Icon(Icons.Default.Close, null, Modifier.size(20.dp).clip(CircleShape).clickable { onChange("") }) }
    }
}

private fun Modifier.shadow8(): Modifier = this.shadow(18.dp, CircleShape, clip = false, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))

/** Floating pill tab bar (top navigation). */
@Composable
fun PillNav(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    val haptic = LocalHapticFeedback.current
    Row(modifier.clip(CircleShape).background(if (g.dark) Color(0xE61B1D29) else Color(0xF2FFFFFF)).border(1.dp, g.stroke, CircleShape).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        tabs.forEachIndexed { i, t ->
            val sel = i == selected
            val bg by animateColorAsState(if (sel) MaterialTheme.colorScheme.primary.copy(alpha = if (g.dark) 0.24f else 0.14f) else Color.Transparent, label = "nav")
            val fg by animateColorAsState(if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, label = "navf")
            Box(Modifier.clip(CircleShape).background(bg).clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(i) }
                .padding(horizontal = 16.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
                Text(t, color = fg, style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium))
            }
        }
    }
}

@Composable
fun Avatar(initials: String, size: Dp = 40.dp, onClick: () -> Unit) {
    val g = LocalGlass.current
    val haptic = LocalHapticFeedback.current
    Box(Modifier.size(size).clip(CircleShape).background(Brush.linearGradient(listOf(g.accent.primary, g.accent.tertiary)))
        .border(1.5.dp, Color.White.copy(alpha = 0.25f), CircleShape).clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        contentAlignment = Alignment.Center) {
        Text(initials.take(2).uppercase(), color = Color.White, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp))
    }
}

/** Round frosted icon button (back etc). */
@Composable
fun GlassIconButton(icon: ImageVector, contentDescription: String?, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val g = LocalGlass.current
    Box(modifier.size(size).clip(CircleShape).background(g.cardStrong).border(1.dp, g.stroke, CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription, Modifier.size(size * 0.48f), tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** Round frosted button with a painter icon (line icons from res/drawable). */
@Composable
fun GlassIconButton(painter: Painter, contentDescription: String?, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 40.dp, frosted: Boolean = true) {
    val g = LocalGlass.current
    Box(modifier.size(size).clip(CircleShape).then(if (frosted) Modifier.background(g.cardStrong).border(1.dp, g.stroke, CircleShape) else Modifier)
        .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painter, contentDescription, Modifier.size(size * 0.5f), tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** Header used by redesigned screens: frosted round back button, centered title, actions. */
@Composable
fun GlassHeader(title: String, onBack: (() -> Unit)?, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp)) {
        if (onBack != null) GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), onBack, Modifier.align(Alignment.CenterStart))
        Column(Modifier.align(Alignment.Center).padding(horizontal = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** Drop-in replacement for Material TopAppBar on older screens: transparent over the mesh, frosted back button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaTopBar(title: @Composable () -> Unit, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(title = title, navigationIcon = navigationIcon, actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent))
}

// ============================================================ empty states

@Composable
fun EmptyState(emoji: String, title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    val g = LocalGlass.current
    val t = rememberInfiniteTransition(label = "float")
    val dy by t.animateFloat(-4f, 4f, infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "dy")
    Column(modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.offset(y = dy.dp).size(96.dp).clip(RoundedCornerShape(32.dp))
            .background(Brush.linearGradient(listOf(g.accent.primary.copy(alpha = 0.35f), g.accent.secondary.copy(alpha = 0.25f))))
            .border(1.dp, g.stroke, RoundedCornerShape(32.dp)), contentAlignment = Alignment.Center) { Text(emoji, fontSize = 42.sp) }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(18.dp)); action() }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.padding(start = 6.dp, top = 8.dp, bottom = 6.dp))
}

/** Small status dot + label. */
@Composable
fun StatusDot(ok: Boolean?, label: String) {
    val c = when (ok) { true -> Color(0xFF3DDC97); false -> MaterialTheme.colorScheme.error; null -> Color(0xFFFFC15E) }
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "a")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(c.copy(alpha = if (ok == null) a else 1f)))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
