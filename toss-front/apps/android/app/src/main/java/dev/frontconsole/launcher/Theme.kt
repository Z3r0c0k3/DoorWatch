package dev.frontconsole.launcher

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class Appearance(val label: String) {
    LIGHT("라이트"), DARK("다크"), SYSTEM("시스템 설정")
}

private val daylight = lightColorScheme(
    primary = Color(0xFF216FE6), onPrimary = Color.White,
    primaryContainer = Color(0xFFE8F3FF), onPrimaryContainer = Color(0xFF1665D8),
    secondary = Color(0xFF4E5968), secondaryContainer = Color(0xFFE5E8EB),
    onSecondaryContainer = Color(0xFF333D4B),
    background = Color(0xFFF2F4F6), onBackground = Color(0xFF191F28),
    surface = Color.White, onSurface = Color(0xFF191F28),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF9FAFB), surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFF2F4F6), surfaceVariant = Color(0xFFF2F4F6),
    onSurfaceVariant = Color(0xFF626D7D), outline = Color(0xFF8B95A1),
    outlineVariant = Color(0xFFE5E8EB), surfaceTint = Color.Transparent,
    error = Color(0xFFD32F40)
)
private val night = darkColorScheme(
    primary = Color(0xFF559DFF), onPrimary = Color.White,
    primaryContainer = Color(0xFF17365C), onPrimaryContainer = Color(0xFF75B1FF),
    secondary = Color(0xFFC3C8D0), secondaryContainer = Color(0xFF363941),
    onSecondaryContainer = Color(0xFFE5E8EB),
    background = Color(0xFF101012), onBackground = Color(0xFFF2F4F6),
    surface = Color(0xFF202124), onSurface = Color(0xFFF2F4F6),
    surfaceContainerLowest = Color(0xFF17181B), surfaceContainerLow = Color(0xFF202124),
    surfaceContainer = Color(0xFF242529), surfaceContainerHigh = Color(0xFF25262A),
    surfaceContainerHighest = Color(0xFF303135), surfaceVariant = Color(0xFF303135),
    onSurfaceVariant = Color(0xFFADB5C0), outline = Color(0xFF8B95A1),
    outlineVariant = Color(0xFF383A40), surfaceTint = Color.Transparent,
    error = Color(0xFFFF818A)
)

internal object Tokens {
    val dark @Composable get() = MaterialTheme.colorScheme === night
    val background @Composable get() = MaterialTheme.colorScheme.background
    val card @Composable get() = MaterialTheme.colorScheme.surface
    val cardAlt @Composable get() = MaterialTheme.colorScheme.surfaceVariant
    val accent @Composable get() = MaterialTheme.colorScheme.onPrimaryContainer
    val primary @Composable get() = if (dark) Color(0xFF2274EB) else MaterialTheme.colorScheme.primary
    val text @Composable get() = MaterialTheme.colorScheme.onSurface
    val subdued @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val line @Composable get() = MaterialTheme.colorScheme.outlineVariant
    val tint @Composable get() = MaterialTheme.colorScheme.primaryContainer
    val danger @Composable get() = MaterialTheme.colorScheme.error
    val success @Composable get() = if (dark) Color(0xFF55DCAB) else Color(0xFF008660)
    val cardShape = RoundedCornerShape(26.dp)
}

private val type = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontSize = 23.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.35).sp),
        bodyLarge = bodyLarge.copy(letterSpacing = (-0.25).sp),
        bodyMedium = bodyMedium.copy(letterSpacing = (-0.2).sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    )
}

@Composable
internal fun FrontTheme(mode: Appearance, activity: ComponentActivity? = null, content: @Composable () -> Unit) {
    val dark = when (mode) {
        Appearance.SYSTEM -> isSystemInDarkTheme()
        Appearance.LIGHT -> false
        Appearance.DARK -> true
    }
    LaunchedEffect(activity, dark) {
        val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK)
        activity?.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
    MaterialTheme(
        colorScheme = if (dark) night else daylight,
        typography = type,
        shapes = Shapes(medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp),
            extraLarge = Tokens.cardShape),
        content = content
    )
}
