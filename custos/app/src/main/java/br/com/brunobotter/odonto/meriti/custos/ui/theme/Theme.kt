package br.com.brunobotter.odonto.meriti.custos.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Light = lightColorScheme(
    primary = Color(0xFF27578F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE2EBFA),
    onPrimaryContainer = Color(0xFF19365B),
    background = Color(0xFFF6F7FA),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEBEDF2),
    onBackground = Color(0xFF1B2029),
    onSurface = Color(0xFF1B2029),
    onSurfaceVariant = Color(0xFF555D69),
    outline = Color(0xFF717986),
    outlineVariant = Color(0xFFDCE0E8),
    tertiaryContainer = Color(0xFFFFE9C4),
    onTertiaryContainer = Color(0xFF592F04),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA8C8FF),
    onPrimary = Color(0xFF102A4C),
    primaryContainer = Color(0xFF2A3547),
    onPrimaryContainer = Color(0xFFDCE8FF),
    background = Color(0xFF141518),
    surface = Color(0xFF1E2024),
    surfaceVariant = Color(0xFF292C32),
    onBackground = Color(0xFFF0F0F2),
    onSurface = Color(0xFFF0F0F2),
    onSurfaceVariant = Color(0xFFBDC0C8),
    outlineVariant = Color(0xFF3C4048),
    tertiaryContainer = Color(0xFF533714),
    onTertiaryContainer = Color(0xFFFFE9C4),
)

@Composable
fun CustosTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = Typography,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(22.dp),
            extraLarge = RoundedCornerShape(28.dp),
        ),
        content = content,
    )
}
