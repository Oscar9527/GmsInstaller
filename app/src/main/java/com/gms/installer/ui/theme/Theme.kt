package com.gms.installer.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

val GoogleBlue = Color(0xFF1A73E8)
val AuroraCyan = Color(0xFF0EA5E9)
val Emerald = Color(0xFF10B981)
val Amber = Color(0xFFF59E0B)
val Coral = Color(0xFFEF4444)
val Violet = Color(0xFF8B5CF6)
val LightBorder = Color(0xFFE4ECF7)
val DarkBorder = Color(0xFF243042)

private val LightColors = lightColorScheme(
    primary = GoogleBlue, onPrimary = Color.White, primaryContainer = Color(0xFFDCEAFF), onPrimaryContainer = Color(0xFF082C65),
    secondary = AuroraCyan, onSecondary = Color.White, secondaryContainer = Color(0xFFD8F1FF), onSecondaryContainer = Color(0xFF073A52),
    tertiary = Emerald, onTertiary = Color.White, tertiaryContainer = Color(0xFFD5F7E9), onTertiaryContainer = Color(0xFF064E3B),
    error = Coral, errorContainer = Color(0xFFFFE2E2),
    background = Color(0xFFF3F6FC), onBackground = Color(0xFF162033),
    surface = Color.White, onSurface = Color(0xFF162033), surfaceVariant = Color(0xFFF4F7FB), onSurfaceVariant = Color(0xFF64748B),
    outline = LightBorder,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA), onPrimary = Color(0xFF062750), primaryContainer = Color(0xFF173B68), onPrimaryContainer = Color(0xFFDCEAFF),
    secondary = Color(0xFF38BDF8), onSecondary = Color(0xFF062D3E), secondaryContainer = Color(0xFF123E53), onSecondaryContainer = Color(0xFFD9F3FF),
    tertiary = Color(0xFF34D399), onTertiary = Color(0xFF042F24), tertiaryContainer = Color(0xFF124637), onTertiaryContainer = Color(0xFFD5F7E9),
    error = Color(0xFFF87171), errorContainer = Color(0xFF5A2025),
    background = Color(0xFF0B1018), onBackground = Color(0xFFE6EDF7),
    surface = Color(0xFF141C27), onSurface = Color(0xFFE6EDF7), surfaceVariant = Color(0xFF1A2431), onSurfaceVariant = Color(0xFFA8B5C7),
    outline = DarkBorder,
)

/** Use for rapidly changing counters so digit widths remain stable. */
val NumericTextStyle = TextStyle(fontFeatureSettings = "tnum", fontFamily = FontFamily.Monospace)

private val InstallerTypography = androidx.compose.material3.Typography(
    displayLarge = TextStyle(fontSize = 57.sp, lineHeight = 64.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    displayMedium = TextStyle(fontSize = 45.sp, lineHeight = 52.sp, fontWeight = FontWeight.Bold),
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.15.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.2.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.25.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.35.sp),
)

@Composable
fun GmsInstallerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = InstallerTypography,
        content = content,
    )
}
