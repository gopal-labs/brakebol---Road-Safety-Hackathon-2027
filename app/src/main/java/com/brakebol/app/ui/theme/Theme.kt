package com.brakebol.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.view.WindowCompat
import com.brakebol.engine.Grade
import com.brakebol.engine.HazardType

/** Brand palette: deep teal + saffron. Light theme first, high contrast; dark theme supported. */
object Brand {
    val Teal = Color(0xFF0B5563)
    val TealDark = Color(0xFF073B45)
    val Saffron = Color(0xFFF59E0B)
    val SaffronDeep = Color(0xFFB45309)
    val Navy = Color(0xFF1E3A5F)
    val Safe = Color(0xFF2E7D32)
    val Danger = Color(0xFFC62828)
    val Simulated = Color(0xFF8A4B00)
    val SimulatedBg = Color(0xFFFFF1D6)
}

private val Light = lightColorScheme(
    primary = Brand.Teal, onPrimary = Color.White,
    primaryContainer = Color(0xFFCFEAEE), onPrimaryContainer = Color(0xFF00262D),
    secondary = Brand.Saffron, onSecondary = Color(0xFF2B1700),
    secondaryContainer = Color(0xFFFFE3B3), onSecondaryContainer = Color(0xFF3A2400),
    tertiary = Brand.Navy, onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD6E3F7), onTertiaryContainer = Color(0xFF0B1F36),
    background = Color(0xFFF6F7F9), onBackground = Color(0xFF14191C),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF14191C),
    surfaceVariant = Color(0xFFECEFF2), onSurfaceVariant = Color(0xFF44505A),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF9FAFB),
    surfaceContainer = Color(0xFFF1F3F5), surfaceContainerHigh = Color(0xFFEBEEF1),
    surfaceContainerHighest = Color(0xFFE4E8EC),
    outline = Color(0xFF8A959E), outlineVariant = Color(0xFFD5DBE0),
    error = Brand.Danger, onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF7FD0DC), onPrimary = Color(0xFF00363F),
    primaryContainer = Color(0xFF0B4F5C), onPrimaryContainer = Color(0xFFCFEAEE),
    secondary = Color(0xFFFFC163), onSecondary = Color(0xFF452B00),
    secondaryContainer = Color(0xFF6B4300), onSecondaryContainer = Color(0xFFFFE3B3),
    tertiary = Color(0xFFAFC8EE), onTertiary = Color(0xFF15304F),
    background = Color(0xFF0E1417), onBackground = Color(0xFFE2E8EB),
    surface = Color(0xFF12191C), onSurface = Color(0xFFE2E8EB),
    surfaceVariant = Color(0xFF26313A), onSurfaceVariant = Color(0xFFBEC8D0),
    surfaceContainer = Color(0xFF1A2226), surfaceContainerHigh = Color(0xFF222B30), surfaceContainerHighest = Color(0xFF2B353B),
    surfaceContainerLow = Color(0xFF151C1F), surfaceContainerLowest = Color(0xFF0B1013),
    outline = Color(0xFF88939B), outlineVariant = Color(0xFF3A464E),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
)

private val base = Typography()
/** Large, readable type: riders glance at the screen. */
val BrakeBolTypography = Typography(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Black, fontSize = 96.sp, lineHeight = 100.sp),
    displayMedium = base.displayMedium.copy(fontWeight = FontWeight.Bold),
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, fontSize = 30.sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, fontSize = 26.sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 21.sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
    bodySmall = base.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.Medium, fontSize = 13.sp),
)

val BrakeBolShapes = Shapes(
    small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun BrakeBolTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = BrakeBolTypography, shapes = BrakeBolShapes, content = content)
}

fun HazardType.color(): Color = when (this) {
    HazardType.SHARP_CURVE -> Color(0xFFD9480F)
    HazardType.SPEED_BREAKER -> Color(0xFFE8A200)
    HazardType.POTHOLE -> Color(0xFF8D5A3B)
    HazardType.BROKEN_ROAD -> Color(0xFF6D4C41)
    HazardType.POOR_LIGHTING -> Color(0xFF5C6BC0)
    HazardType.CROSSING -> Color(0xFF1976D2)
}

fun Grade.color(): Color = when (this) {
    Grade.WARNING_WORKS -> Brand.Safe
    Grade.CHANGE_ALERT -> Color(0xFFB26A00)
    Grade.FIX_ROAD -> Brand.Danger
    Grade.NOT_ENOUGH_DATA -> Color(0xFF6B7780)
}

val SpeedStyle = TextStyle(fontWeight = FontWeight.Black, fontSize = 112.sp, lineHeight = 112.sp)
