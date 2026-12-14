package com.airmesh.core.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * AirMesh design tokens: deep charcoal-navy surfaces, restrained electric
 * blue primary, cyan secondary. Dark is the signature look; light keeps the
 * same hue family. Dynamic colour is opt-in so the brand stays consistent.
 */
object AirMeshColors {
    val Navy950 = Color(0xFF070D18)
    val Navy900 = Color(0xFF0B1220)
    val Navy850 = Color(0xFF101A2E)
    val Navy800 = Color(0xFF16233C)
    val Navy700 = Color(0xFF22345A)
    val ElectricBlue = Color(0xFF2F7CF6)
    val ElectricBlueLight = Color(0xFF7FB2FF)
    val Cyan = Color(0xFF22D3EE)
    val CyanDim = Color(0xFF0E7490)
    val TextPrimaryDark = Color(0xFFE8EEF7)
    val TextSecondaryDark = Color(0xFF9FB0C7)
    val Success = Color(0xFF34D399)
    val Warning = Color(0xFFFBBF24)
    val ErrorRed = Color(0xFFF87171)
}

private val DarkScheme = darkColorScheme(
    primary = AirMeshColors.ElectricBlue,
    onPrimary = Color.White,
    primaryContainer = AirMeshColors.Navy700,
    onPrimaryContainer = AirMeshColors.ElectricBlueLight,
    secondary = AirMeshColors.Cyan,
    onSecondary = Color(0xFF06222B),
    secondaryContainer = Color(0xFF0C3442),
    onSecondaryContainer = Color(0xFFA5F3FC),
    background = AirMeshColors.Navy900,
    onBackground = AirMeshColors.TextPrimaryDark,
    surface = AirMeshColors.Navy850,
    onSurface = AirMeshColors.TextPrimaryDark,
    surfaceVariant = AirMeshColors.Navy800,
    onSurfaceVariant = AirMeshColors.TextSecondaryDark,
    outline = Color(0xFF33486E),
    outlineVariant = Color(0xFF22345A),
    error = AirMeshColors.ErrorRed,
    onError = Color(0xFF2B0A0A),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF1D63D8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9E7FE),
    onPrimaryContainer = Color(0xFF0B2E66),
    secondary = Color(0xFF0E7490),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF083344),
    background = Color(0xFFF4F7FC),
    onBackground = Color(0xFF0B1220),
    surface = Color.White,
    onSurface = Color(0xFF0B1220),
    surfaceVariant = Color(0xFFE2EAF6),
    onSurfaceVariant = Color(0xFF42536E),
    outline = Color(0xFF8FA3C2),
    outlineVariant = Color(0xFFC4D2E8),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

private val AirMeshTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp, lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 16.sp, lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 18.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.6.sp,
    ),
)

enum class ThemePreference { SYSTEM, LIGHT, DARK }

@Composable
fun AirMeshTheme(
    preference: ThemePreference = ThemePreference.DARK,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (preference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkScheme
        else -> LightScheme
    }
    MaterialTheme(colorScheme = scheme, typography = AirMeshTypography, content = content)
}
