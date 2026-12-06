package com.jinof.apm

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF242424)
private val SecondaryInk = Color(0xFF505050)
private val LightGray = Color(0xFFE6E6E6)

private val ApmColors = lightColorScheme(
    primary = Ink,
    onPrimary = Color.White,
    primaryContainer = LightGray,
    onPrimaryContainer = Ink,
    inversePrimary = LightGray,
    secondary = SecondaryInk,
    onSecondary = Color.White,
    secondaryContainer = LightGray,
    onSecondaryContainer = Ink,
    tertiary = SecondaryInk,
    onTertiary = Color.White,
    tertiaryContainer = LightGray,
    onTertiaryContainer = Ink,
    background = Color.White,
    onBackground = Ink,
    surface = Color.White,
    onSurface = Ink,
    surfaceVariant = Color(0xFFF0F0F0),
    onSurfaceVariant = SecondaryInk,
    surfaceTint = Color.White,
    inverseSurface = Ink,
    inverseOnSurface = Color.White,
    outline = Color(0xFF737373),
    outlineVariant = Color(0xFFCCCCCC),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFDADADA),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF5F5F5),
    surfaceContainerHigh = Color(0xFFEFEFEF),
    surfaceContainerHighest = LightGray,
)

internal fun ComponentActivity.enableApmEdgeToEdge() {
    val whiteBar = SystemBarStyle.light(android.graphics.Color.WHITE, android.graphics.Color.BLACK)
    enableEdgeToEdge(statusBarStyle = whiteBar, navigationBarStyle = whiteBar)
}

private val ApmTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 36.sp,
        lineHeight = 44.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
)

private val ApmShapes = Shapes(
    small = RoundedCornerShape(10),
    medium = RoundedCornerShape(18),
    large = RoundedCornerShape(28),
)

@Composable
fun ApmTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ApmColors,
        typography = ApmTypography,
        shapes = ApmShapes,
        content = content,
    )
}
