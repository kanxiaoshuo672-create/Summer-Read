package com.dsh.link

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 与手表端 M3E 圆角令牌对齐的卡片形状。 */
internal val CardShape = RoundedCornerShape(20.dp)

internal val SummerDark = darkColorScheme(
    primary = Color(0xFF7FD8C4),
    onPrimary = Color(0xFF06211C),
    primaryContainer = Color(0xFF1E4D45),
    onPrimaryContainer = Color(0xFFA8F2E2),
    secondary = Color(0xFFB9C8C3),
    onSecondary = Color(0xFF17211E),
    secondaryContainer = Color(0xFF2C3B37),
    onSecondaryContainer = Color(0xFFD5E5DF),
    tertiary = Color(0xFFD9C2A0),
    onTertiary = Color(0xFF2B2112),
    tertiaryContainer = Color(0xFF4A3B26),
    onTertiaryContainer = Color(0xFFF4E2C8),
    background = Color(0xFF0D1315),
    onBackground = Color(0xFFE3ECE8),
    surface = Color(0xFF141C1F),
    surfaceContainerLowest = Color(0xFF080D0E),
    surfaceContainerLow = Color(0xFF111A1C),
    surfaceContainer = Color(0xFF162124),
    surfaceContainerHigh = Color(0xFF1B2629),
    surfaceContainerHighest = Color(0xFF202D30),
    onSurface = Color(0xFFE3ECE8),
    surfaceVariant = Color(0xFF253136),
    onSurfaceVariant = Color(0xFFA4B7B0),
    outline = Color(0xFF4B5D57),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3B0906),
    errorContainer = Color(0xFF53201C),
    onErrorContainer = Color(0xFFFFDAD5),
)

/** 户外强光下的浅色青绿方案；与 SummerDark 共用同一语义色槽。 */
internal val SummerLight = lightColorScheme(
    primary = Color(0xFF006B60),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9CF0E2),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF4A635F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD0E8E3),
    onSecondaryContainer = Color(0xFF10201D),
    tertiary = Color(0xFF3D6373),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC0E8F5),
    onTertiaryContainer = Color(0xFF001F28),
    background = Color(0xFFF5FAF8),
    onBackground = Color(0xFF171D1B),
    surface = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F6F3),
    surfaceContainer = Color(0xFFEBF1EE),
    surfaceContainerHigh = Color(0xFFE9EFEC),
    surfaceContainerHighest = Color(0xFFE3EAE6),
    onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDCE5E1),
    onSurfaceVariant = Color(0xFF3F4946),
    outline = Color(0xFF6F7975),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)
