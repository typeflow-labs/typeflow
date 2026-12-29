// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val OneUiDarkColorScheme = darkColorScheme(
    primary = Color(0xFF3E82FF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1F3666),
    onPrimaryContainer = Color(0xFFDCE7FF),
    secondary = Color(0xFF8E95A5),
    onSecondary = Color.White,
    background = Color(0xFF0B0B0E),
    onBackground = Color(0xFFF5F5F8),
    surface = Color(0xFF0B0B0E),
    onSurface = Color(0xFFF5F5F8),
    surfaceVariant = Color(0xFF25252D),
    onSurfaceVariant = Color(0xFF9A9AA4),
    surfaceContainerLowest = Color(0xFF0B0B0E),
    surfaceContainerLow = Color(0xFF151519),
    surfaceContainer = Color(0xFF1C1C21),
    surfaceContainerHigh = Color(0xFF26262E),
    surfaceContainerHighest = Color(0xFF303039),
    outline = Color(0xFF3E3E4A),
    outlineVariant = Color(0xFF2B2B34),
)

private val OneUiLightColorScheme = lightColorScheme(
    primary = Color(0xFF0072DE),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEBFF),
    onPrimaryContainer = Color(0xFF002B5C),
    secondary = Color(0xFF5D6370),
    onSecondary = Color.White,
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF151518),
    surface = Color(0xFFF2F2F7),
    onSurface = Color(0xFF151518),
    surfaceVariant = Color(0xFFE7E7EF),
    onSurfaceVariant = Color(0xFF6B6B76),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F7FB),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE9E9F1),
    surfaceContainerHighest = Color(0xFFDFDFE9),
    outline = Color(0xFFC6C6D2),
    outlineVariant = Color(0xFFE6E6EE),
)

private val OneUiShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun Theme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val base = Typography()
    val colorScheme = if (dark) OneUiDarkColorScheme else OneUiLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        shapes = OneUiShapes,
        typography = Typography(
            headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold),
            titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
            titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            bodyLarge = base.bodyLarge.copy(fontWeight = FontWeight.Normal),
            bodyMedium = base.bodyMedium,
            bodySmall = base.bodySmall,
        ),
        content = content
    )
}

const val previewDark = true
