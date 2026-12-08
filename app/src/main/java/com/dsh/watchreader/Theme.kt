package com.dsh.watchreader

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 角色顺序与旧色板保持一致：底/正文/次要/表面/主色，其后为容器与语义色。
private val PALETTES: Array<LongArray> = arrayOf(
    longArrayOf(
        0xFF101016, 0xFFD8D2C9, 0xFFB9B3BF, 0xFF1B1B22, 0xFFBFAEE8,
        0xFF381E72, 0xFF4F378B, 0xFFEADDFF, 0xFFCCC2DC, 0xFF4A4458,
        0xFFE8DEF8, 0xFFEFB8C8, 0xFF633B48, 0xFFFFD9E2, 0xFF14111A,
        0xFF26222F, 0xFF938F99, 0xFFFFB4AB, 0xFF690005, 0x99000000,
    ),
    longArrayOf(
        0xFF111318, 0xFFD4D2CA, 0xFFB5B6BE, 0xFF1B1B20, 0xFF94B5EC,
        0xFF003063, 0xFF244A7A, 0xFFD6E3FF, 0xFFBFC6DC, 0xFF3A4055,
        0xFFDBE2F9, 0xFF8FD5C9, 0xFF1F4B45, 0xFFB0F0E4, 0xFF111518,
        0xFF252A30, 0xFF8C9199, 0xFFFFB4AB, 0xFF690005, 0x99000000,
    ),
    longArrayOf(
        0xFFFFF8F2, 0xFF211A14, 0xFF5C4A3E, 0xFFF4E9DC, 0xFF8A4F00,
        0xFFFFFFFF, 0xFFFFDDBB, 0xFF2C1600, 0xFF735A3F, 0xFFF6DFC4,
        0xFF291806, 0xFF006B60, 0xFF9EF2E4, 0xFF00201C, 0xFFFFF8F2,
        0xFFEADFD2, 0xFF897468, 0xFFBA1A1A, 0xFFFFFFFF, 0x99000000,
    ),
    longArrayOf(
        0xFFFEF7FF, 0xFF1D1B20, 0xFF49454F, 0xFFF3EDF7, 0xFF6750A4,
        0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D, 0xFF625B71, 0xFFE8DEF8,
        0xFF1D192B, 0xFF7D5260, 0xFFFFD8E4, 0xFF31111D, 0xFFFEF7FF,
        0xFFECE6F0, 0xFF79747E, 0xFFB3261E, 0xFFFFFFFF, 0x99000000,
    ),
    longArrayOf(
        0xFFF5FAF8, 0xFF171D1B, 0xFF3F4946, 0xFFE9EFEC, 0xFF006B60,
        0xFFFFFFFF, 0xFF9CF0E2, 0xFF00201C, 0xFF4A635F, 0xFFD0E8E3,
        0xFF10201D, 0xFF3D6373, 0xFFC0E8F5, 0xFF001F28, 0xFFF2F7F5,
        0xFFE3EAE6, 0xFF6F7975, 0xFFBA1A1A, 0xFFFFFFFF, 0x99000000,
    ),
)

val THEME_NAMES = arrayOf("极光黑", "深灰", "米黄", "白底", "青瓷")

fun isDarkTheme(index: Int): Boolean = index <= 1

fun paletteOf(index: Int): LongArray = PALETTES[index.coerceIn(0, PALETTES.size - 1)]

private fun schemeFor(index: Int): ColorScheme {
    val p = paletteOf(index)
    fun c(i: Int) = Color(p[i])
    val dark = isDarkTheme(index)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(4),
        onPrimary = c(5),
        primaryContainer = c(6),
        onPrimaryContainer = c(7),
        secondary = c(8),
        onSecondary = c(5),
        secondaryContainer = c(9),
        onSecondaryContainer = c(10),
        tertiary = c(11),
        onTertiary = c(5),
        tertiaryContainer = c(12),
        onTertiaryContainer = c(13),
        background = c(0),
        onBackground = c(1),
        surface = c(0),
        onSurface = c(1),
        surfaceVariant = c(14),
        onSurfaceVariant = c(2),
        surfaceTint = c(4),
        surfaceContainerLowest = c(0),
        surfaceContainerLow = c(14),
        surfaceContainer = c(3),
        surfaceContainerHigh = c(15),
        surfaceContainerHighest = c(15),
        inverseSurface = c(1),
        inverseOnSurface = c(0),
        inversePrimary = c(4),
        outline = c(16),
        outlineVariant = lerp(c(16), c(0), 0.55f),
        error = c(17),
        onError = c(18),
        errorContainer = lerp(c(17), c(0), 0.75f),
        onErrorContainer = c(17),
        scrim = c(19),
    )
}

private fun typography(scale: Float): Typography {
    fun t(size: Float, line: Float, weight: FontWeight = FontWeight.Normal) = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = weight,
        fontSize = (size * scale).sp,
        lineHeight = (line * scale).sp,
    )
    return Typography(
        displayLarge = t(32f, 38f, FontWeight.SemiBold),
        displayMedium = t(28f, 34f, FontWeight.SemiBold),
        displaySmall = t(26f, 32f, FontWeight.SemiBold),
        headlineLarge = t(24f, 30f, FontWeight.SemiBold),
        headlineMedium = t(21f, 27f, FontWeight.SemiBold),
        headlineSmall = t(19f, 25f, FontWeight.Medium),
        titleLarge = t(20f, 26f, FontWeight.Medium),
        titleMedium = t(16f, 22f, FontWeight.Medium),
        titleSmall = t(14f, 20f, FontWeight.Medium),
        bodyLarge = t(15f, 22f),
        bodyMedium = t(14f, 21f),
        bodySmall = t(12f, 18f),
        labelLarge = t(12f, 16f, FontWeight.Medium),
        labelMedium = t(11f, 15f, FontWeight.Medium),
        labelSmall = t(10f, 14f, FontWeight.Medium),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Immutable
data class Dimens(val scale: Float)

val LocalDimens = compositionLocalOf { Dimens(1f) }

/** 设计单位：1u = 1dp × (应用 DPI / 320)，与旧版 Ui.unit 等价。 */
val Int.u: Dp @Composable get() = (this * LocalDimens.current.scale).dp
val Float.u: Dp @Composable get() = (this * LocalDimens.current.scale).dp
val Int.us: TextUnit @Composable get() = (this * LocalDimens.current.scale).sp
val Float.us: TextUnit @Composable get() = (this * LocalDimens.current.scale).sp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SummerReadTheme(themeIndex: Int, dpi: Int, content: @Composable () -> Unit) {
    val dimen = remember(dpi) { Dimens(dpi.coerceIn(Prefs.DPI_MIN, Prefs.DPI_MAX) / Prefs.DPI_BASE.toFloat()) }
    val scheme = remember(themeIndex) { schemeFor(themeIndex) }
    val type = remember(dimen.scale) { typography(dimen.scale) }
    MaterialTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        shapes = AppShapes,
        typography = type,
    ) {
        CompositionLocalProvider(LocalDimens provides dimen, content = content)
    }
}
