package com.wdtt.client

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

// ═══ Inter Font Family ═══
val InterFontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

// ═══ Типография на Inter ═══
val WDTTTypography = Typography(
    displayLarge = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Bold, fontSize = 57.sp, lineHeight = 64.sp),
    displayMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Bold, fontSize = 45.sp, lineHeight = 52.sp),
    displaySmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 44.sp),
    headlineLarge = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    headlineSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleLarge = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    titleSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    bodyLarge = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = InterFontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

private val ShadowLinkDarkColorScheme = darkColorScheme(
    primary = Color(0xFF7ECDFF),
    onPrimary = Color(0xFF061827),
    primaryContainer = Color(0xFF203346),
    onPrimaryContainer = Color(0xFFF4F7FB),
    secondary = Color(0xFFAFBBCB),
    onSecondary = Color(0xFF0B0E12),
    secondaryContainer = Color(0xFF112535),
    onSecondaryContainer = Color(0xFF98D8FF),
    tertiary = Color(0xFF73E2BC),
    onTertiary = Color(0xFF073D2B),
    tertiaryContainer = Color(0xFF174E3A),
    onTertiaryContainer = Color(0xFFD7F7E9),
    background = Color(0xFF0B0E12),
    onBackground = Color(0xFFF4F7FB),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFF4F7FB),
    surfaceVariant = Color(0xFF212B36),
    onSurfaceVariant = Color(0xFFAFBBCB),
    outline = Color(0xFF435363),
    outlineVariant = Color(0xFF29323C),
    error = Color(0xFFFFA7AE),
    onError = Color(0xFF4A1017),
    errorContainer = Color(0xFF651D29),
    onErrorContainer = Color(0xFFFFE4E7),
    inverseSurface = Color(0xFFF4F7FB),
    inverseOnSurface = Color(0xFF161B22),
    inversePrimary = Color(0xFF236FD1),
    surfaceTint = Color(0xFF7ECDFF),
)

private val ShadowLinkShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
)

// ═══ Расширенные цвета для кастомных элементов ═══
object WDTTColors {
    // Статус: подключено
    val connected = Color(0xFF4CAF50)

    // Статус: предупреждение
    val warning = Color(0xFFFFA726)

    // Терминал (логи)
    val terminalBg = Color(0xFF1A1A2E)
    val terminalBgDark = Color(0xFF0D0D1A)
    val terminalText = Color(0xFFE0E0E0)
    val terminalGreen = Color(0xFF4CAF50)
    val terminalBlue = Color(0xFF42A5F5)
    val terminalRed = Color(0xFFEF5350)
    val terminalCounter = Color(0xFF1E88E5)
}

internal fun ComponentActivity.enableShadowLinkEdgeToEdge() {
    val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
}

@Composable
fun WDTTTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ShadowLinkDarkColorScheme,
        typography = WDTTTypography,
        shapes = ShadowLinkShapes,
        content = content
    )
}
