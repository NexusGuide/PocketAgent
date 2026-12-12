@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.pocketagent.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.app.R

/**
 * "Nocturne" — Pocket Agent's own visual language: deep ink backgrounds with a slow aurora mesh,
 * frosted translucent cards, pill controls and one accent palette the user picks.
 */
@Immutable
data class Accent(val id: String, val primary: Color, val secondary: Color, val tertiary: Color, val onPrimary: Color = Color.White)

object Accents {
    val Aurora = Accent("aurora", Color(0xFF8B7CFF), Color(0xFF3FD8C7), Color(0xFFFF8FB1))
    val Ember = Accent("ember", Color(0xFFFF7A59), Color(0xFFFFC15E), Color(0xFFFF5E8A))
    val Lagoon = Accent("lagoon", Color(0xFF41B8FF), Color(0xFF5CF2B2), Color(0xFF8B9DFF), Color(0xFF00121F))
    val Orchid = Accent("orchid", Color(0xFFE26CFF), Color(0xFF8E7BFF), Color(0xFF5DE0FF))
    val Jade = Accent("jade", Color(0xFF34D399), Color(0xFF60A5FA), Color(0xFFFBBF24), Color(0xFF00210F))
    val all = listOf(Aurora, Ember, Lagoon, Orchid, Jade)
    fun of(id: String) = all.firstOrNull { it.id == id } ?: Aurora
}

/** Extra tokens not in Material's scheme. */
@Immutable
data class Glass(
    val dark: Boolean,
    val card: Color,          // frosted card fill
    val cardStrong: Color,    // pills, inputs
    val stroke: Color,        // hairline border
    val divider: Color,
    val bgTop: Color, val bgBottom: Color,
    val blobA: Color, val blobB: Color, val blobC: Color,
    val accent: Accent,
)

val LocalGlass = staticCompositionLocalOf { glassFor(true, Accents.Aurora) }

fun glassFor(dark: Boolean, a: Accent) = if (dark) Glass(
    dark = true, card = Color(0x1FFFFFFF), cardStrong = Color(0x2EFFFFFF),
    stroke = Color(0x1AFFFFFF), divider = Color(0x14FFFFFF),
    bgTop = Color(0xFF0B0C14), bgBottom = Color(0xFF07080D),
    blobA = a.primary.copy(alpha = 0.45f), blobB = a.secondary.copy(alpha = 0.32f), blobC = a.tertiary.copy(alpha = 0.22f), accent = a,
) else Glass(
    dark = false, card = Color(0xB3FFFFFF), cardStrong = Color(0xE6FFFFFF),
    stroke = Color(0x14000000), divider = Color(0x12000000),
    bgTop = Color(0xFFEEF0F8), bgBottom = Color(0xFFF7F7FB),
    blobA = a.primary.copy(alpha = 0.30f), blobB = a.secondary.copy(alpha = 0.26f), blobC = a.tertiary.copy(alpha = 0.18f), accent = a,
)

private fun darkScheme(a: Accent) = darkColorScheme(
    primary = a.primary, onPrimary = a.onPrimary,
    primaryContainer = a.primary.copy(alpha = 0.22f).compositeOver(Color(0xFF12131C)), onPrimaryContainer = Color(0xFFEDEBFF),
    secondary = a.secondary, onSecondary = Color(0xFF00201B),
    secondaryContainer = a.secondary.copy(alpha = 0.18f).compositeOver(Color(0xFF12131C)), onSecondaryContainer = Color(0xFFD8FFF8),
    tertiary = a.tertiary, tertiaryContainer = a.tertiary.copy(alpha = 0.18f).compositeOver(Color(0xFF12131C)), onTertiaryContainer = Color(0xFFFFE3EC),
    background = Color.Transparent, onBackground = Color(0xFFECEDF3),
    surface = Color(0xFF12131B), onSurface = Color(0xFFECEDF3),
    surfaceVariant = Color(0xFF1C1E29), onSurfaceVariant = Color(0xFFA9ADBF),
    surfaceContainerLowest = Color(0xFF08090E), surfaceContainerLow = Color(0xFF111219), surfaceContainer = Color(0xFF161822),
    surfaceContainerHigh = Color(0xFF1B1D29), surfaceContainerHighest = Color(0x24FFFFFF), // translucent → frosted Material cards
    surfaceTint = a.primary,
    outline = Color(0xFF4A4E62), outlineVariant = Color(0xFF2A2D3B),
    error = Color(0xFFFF8A8A), errorContainer = Color(0xFF3A1820), onErrorContainer = Color(0xFFFFD9DC),
    inverseSurface = Color(0xFFECEDF3), inverseOnSurface = Color(0xFF12131B),
)

private fun lightScheme(a: Accent) = lightColorScheme(
    primary = a.primary.darken(0.18f), onPrimary = Color.White,
    primaryContainer = a.primary.copy(alpha = 0.16f).compositeOver(Color.White), onPrimaryContainer = Color(0xFF1B1446),
    secondary = a.secondary.darken(0.35f), onSecondary = Color.White,
    secondaryContainer = a.secondary.copy(alpha = 0.18f).compositeOver(Color.White), onSecondaryContainer = Color(0xFF00332B),
    tertiary = a.tertiary.darken(0.25f), tertiaryContainer = a.tertiary.copy(alpha = 0.18f).compositeOver(Color.White),
    background = Color.Transparent, onBackground = Color(0xFF14151C),
    surface = Color(0xFFFAFAFD), onSurface = Color(0xFF14151C),
    surfaceVariant = Color(0xFFEDEEF4), onSurfaceVariant = Color(0xFF5B5F70),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF6F6FA), surfaceContainer = Color(0xFFF1F2F7),
    surfaceContainerHigh = Color(0xFFECEDF3), surfaceContainerHighest = Color(0xB8FFFFFF),
    surfaceTint = a.primary,
    outline = Color(0xFFB7BACA), outlineVariant = Color(0xFFDCDEE8),
    error = Color(0xFFD93B4C), errorContainer = Color(0xFFFFE1E4),
)

fun Color.compositeOver(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a), 1f)
}
fun Color.darken(f: Float) = Color(red * (1 - f), green * (1 - f), blue * (1 - f), alpha)

val InterFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold), Font(R.font.inter_bold, FontWeight.Bold),
)
/** Vazirmatn also contains Latin glyphs, so it is used for the whole UI in Persian. */
val VazirFamily = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal), Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold), Font(R.font.vazirmatn_bold, FontWeight.Bold),
)

/**
 * Type scale. Vazirmatn's natural line height is ~1.56 em (Inter ~1.21 em), so Persian gets roomier line heights
 * (body 1.75×, titles 1.55×, headlines 1.4×) to keep diacritics and descenders from colliding; text is centred
 * in its line box so buttons and chips stay visually balanced.
 */
private fun typography(f: FontFamily, scale: Float, persian: Boolean): Typography {
    val lhs = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
    fun st(size: Int, line: Int, w: FontWeight, ls: Double = 0.0, faMul: Float = 1.75f) = TextStyle(
        fontFamily = f, fontSize = (size * scale).sp,
        lineHeight = (if (persian) maxOf(line.toFloat(), size * faMul) else line.toFloat()).times(scale).sp,
        fontWeight = w, letterSpacing = (if (persian) 0.0 else ls).sp, lineHeightStyle = lhs,
    )
    return Typography(
        displayLarge = st(44, 52, FontWeight.Bold, -1.0, 1.35f), displayMedium = st(36, 44, FontWeight.Bold, -0.8, 1.35f), displaySmall = st(30, 38, FontWeight.Bold, -0.6, 1.4f),
        headlineLarge = st(26, 34, FontWeight.Bold, -0.5, 1.4f), headlineMedium = st(23, 30, FontWeight.SemiBold, -0.3, 1.45f), headlineSmall = st(20, 28, FontWeight.SemiBold, -0.2, 1.5f),
        titleLarge = st(18, 26, FontWeight.SemiBold, -0.1, 1.55f), titleMedium = st(15, 22, FontWeight.SemiBold, faMul = 1.6f), titleSmall = st(14, 20, FontWeight.SemiBold, faMul = 1.6f),
        bodyLarge = st(15, 23, FontWeight.Normal), bodyMedium = st(14, 21, FontWeight.Normal), bodySmall = st(12, 17, FontWeight.Normal, faMul = 1.7f),
        labelLarge = st(14, 20, FontWeight.Medium, faMul = 1.5f), labelMedium = st(12, 16, FontWeight.Medium, faMul = 1.5f), labelSmall = st(11, 14, FontWeight.Medium, faMul = 1.5f),
    )
}

/** Vazirmatn with Persian line height, for any style (used for Persian content shown in an English UI). */
fun TextStyle.persian(): TextStyle {
    val size = if (fontSize.isSp) fontSize.value else 14f
    return copy(fontFamily = VazirFamily, letterSpacing = 0.sp, lineHeight = maxOf(if (lineHeight.isSp) lineHeight.value else 0f, size * 1.75f).sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
}

/** Style for user/model content: switches to Vazirmatn when [text] contains Persian/Arabic letters. */
fun TextStyle.forContent(text: String): TextStyle = if (com.pocketagent.app.util.Bidi.hasRtl(text)) persian() else this

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(32.dp),
)

object CodeColors {
    /** v1.3.4 (UI-03): Compose state, so switching the theme recolors code that is already on screen. */
    var dark by androidx.compose.runtime.mutableStateOf(true)
    val keyword get() = if (dark) Color(0xFFC6A6FF) else Color(0xFF7B1FA2)
    val string get() = if (dark) Color(0xFFA6E3A1) else Color(0xFF2E7D32)
    val comment get() = if (dark) Color(0xFF6C7086) else Color(0xFF8A8F99)
    val number get() = if (dark) Color(0xFFFAB387) else Color(0xFFD84315)
    val type get() = if (dark) Color(0xFFF9E2AF) else Color(0xFF9A6700)
    val tag get() = if (dark) Color(0xFFF38BA8) else Color(0xFFC62828)
    val added get() = if (dark) Color(0x2E3FD88A) else Color(0xFFDDF5E3)
    val removed get() = if (dark) Color(0x33FF6B81) else Color(0xFFFBE0E3)
    val addedText get() = if (dark) Color(0xFF8FF0B4) else Color(0xFF1B5E20)
    val removedText get() = if (dark) Color(0xFFFF9AA9) else Color(0xFFB71C1C)
    val codeBg get() = if (dark) Color(0xCC0A0B12) else Color(0xFFF3F4F9)
}

@Composable
fun PocketTheme(theme: String, accent: String = "aurora", fontScale: Float = 1f, content: @Composable () -> Unit) {
    val dark = when (theme) { "light" -> false; "system" -> isSystemInDarkTheme(); else -> true }
    if (CodeColors.dark != dark) CodeColors.dark = dark
    val a = Accents.of(accent)
    val persian = LocalConfiguration.current.locales.get(0)?.language == "fa"
    val fam = if (persian) VazirFamily else InterFamily
    CompositionLocalProvider(LocalGlass provides glassFor(dark, a)) {
        val scheme = if (dark) darkScheme(a) else lightScheme(a)
        MaterialTheme(colorScheme = scheme, typography = typography(fam, fontScale.coerceIn(0.85f, 1.3f), persian), shapes = AppShapes) {
            // Screens draw straight on the mesh background (no Surface), so give text a readable default colour.
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}
