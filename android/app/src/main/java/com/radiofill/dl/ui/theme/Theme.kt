package com.radiofill.dl.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Цвета тем — из ТЗ ПК §2.1 без изменений (те же, что в макете). */
@Immutable
data class Palette(
    val dark: Boolean,
    val bg1: Color, val bg2: Color,
    val bar: Color, val sheet: Color,
    val card: Color, val cardHover: Color,
    val text: Color, val text2: Color, val dim: Color,
    val btn: Color, val btnIcon: Color,
    val track: Color, val fill1: Color, val fill2: Color,
    val line: Color, val hl: Color,
    val red: Color = Color(0xFFE5484D),
) {
    val background get() = Brush.verticalGradient(listOf(bg1, bg2))
    val fill get() = Brush.horizontalGradient(listOf(fill1, fill2))
}

val Graphite = Palette(
    dark = true,
    bg1 = Color(0xFF3A3D42), bg2 = Color(0xFF1C1D20),
    bar = Color(0xFF121314), sheet = Color(0xFF1E2023),
    card = Color(0xFF26282C), cardHover = Color(0xFF313439),
    text = Color(0xFFF2F3F5), text2 = Color(0xFFA5AAB2), dim = Color(0x52F2F3F5),
    btn = Color(0xFFE6E8EB), btnIcon = Color(0xFF1C1D20),
    track = Color(0xFF4A4D53), fill1 = Color(0xFF9EA3AB), fill2 = Color(0xFFE6E8EB),
    line = Color(0x12FFFFFF), hl = Color(0x1AFFFFFF),
)

val Platinum = Palette(
    dark = false,
    bg1 = Color(0xFFF7F8FA), bg2 = Color(0xFFDADDE2),
    bar = Color(0xFFE4E7EB), sheet = Color(0xFFF3F4F6),
    card = Color(0xFFFFFFFF), cardHover = Color(0xFFF1F2F4),
    text = Color(0xFF1D1F22), text2 = Color(0xFF5F646B), dim = Color(0x4D1D1F22),
    btn = Color(0xFF2B2D31), btnIcon = Color(0xFFF7F8FA),
    track = Color(0xFFC4C8CE), fill1 = Color(0xFF6B7078), fill2 = Color(0xFF2B2D31),
    line = Color(0x14000000), hl = Color(0x12000000),
)

val LocalPalette = staticCompositionLocalOf { Graphite }

/** Цвета обложек-заглушек (как .g1…g8 в макете). */
val CoverTints = listOf(
    Color(0xFF5B6B8C), Color(0xFF7A5A8C), Color(0xFF5A8C6B), Color(0xFF8C5A5A),
    Color(0xFF8C7A5A), Color(0xFF5A7F8C), Color(0xFF6B5A8C), Color(0xFF8C5A75),
)

fun tintFor(key: String): Color = CoverTints[(key.hashCode() and 0x7fffffff) % CoverTints.size]

@Composable
fun isDarkTheme(theme: String): Boolean = when (theme) {
    "light" -> false
    "system" -> isSystemInDarkTheme()
    else -> true
}

@Composable
private fun animated(c: Color): Color = animateColorAsState(c, tween(350), label = "theme").value

@Composable
fun RadioFillTheme(dark: Boolean, content: @Composable () -> Unit) {
    val t = if (dark) Graphite else Platinum
    val p = t.copy(
        bg1 = animated(t.bg1), bg2 = animated(t.bg2), bar = animated(t.bar), sheet = animated(t.sheet),
        card = animated(t.card), text = animated(t.text), text2 = animated(t.text2),
        btn = animated(t.btn), btnIcon = animated(t.btnIcon), track = animated(t.track),
    )
    val scheme = if (dark) {
        darkColorScheme(
            primary = p.btn, onPrimary = p.btnIcon, background = p.bg2, onBackground = p.text,
            surface = p.sheet, onSurface = p.text, surfaceVariant = p.card, onSurfaceVariant = p.text2,
            surfaceContainer = p.sheet, surfaceContainerHigh = p.card, surfaceContainerHighest = p.cardHover,
            surfaceContainerLow = p.sheet, outline = p.track, outlineVariant = p.line, secondaryContainer = p.hl,
            onSecondaryContainer = p.text, error = p.red,
        )
    } else {
        lightColorScheme(
            primary = p.btn, onPrimary = p.btnIcon, background = p.bg2, onBackground = p.text,
            surface = p.sheet, onSurface = p.text, surfaceVariant = p.card, onSurfaceVariant = p.text2,
            surfaceContainer = p.sheet, surfaceContainerHigh = p.card, surfaceContainerHighest = p.cardHover,
            surfaceContainerLow = p.sheet, outline = p.track, outlineVariant = p.line, secondaryContainer = p.hl,
            onSecondaryContainer = p.text, error = p.red,
        )
    }
    val base = Typography()
    val typo = base.copy(
        headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
        titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold),
        bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
        bodyMedium = TextStyle(fontSize = 14.sp),
        bodySmall = TextStyle(fontSize = 12.5.sp),
        labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = typo, content = content)
    }
}
