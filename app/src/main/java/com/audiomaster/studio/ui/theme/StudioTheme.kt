package com.audiomaster.studio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object StudioColors {
    val ChassisBg = Color(0xFF0B0E12)
    val RackSurface = Color(0xFF141820)
    val CardSurface = Color(0xFF1A202B)
    val PanelBorder = Color(0xFF28303E)
    val TextPrimary = Color(0xFFEDF2F7)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    val SpectrumCyan = Color(0xFF00E5FF)
    val WarmthAmber = Color(0xFFFFB300)
    val MeterGreen = Color(0xFF00E676)
    val MeterYellow = Color(0xFFFFD600)
    val MeterRed = Color(0xFFFF3D57)
    val BypassPurple = Color(0xFFBB86FC)
    val RecordRed = Color(0xFFFF2E4C)
    val SelectionOverlay = Color(0x4400E5FF)
}

private val StudioDarkColorScheme = darkColorScheme(
    primary = StudioColors.SpectrumCyan,
    onPrimary = Color(0xFF041418),
    secondary = StudioColors.WarmthAmber,
    onSecondary = Color(0xFF1B1200),
    tertiary = StudioColors.MeterGreen,
    background = StudioColors.ChassisBg,
    onBackground = StudioColors.TextPrimary,
    surface = StudioColors.RackSurface,
    onSurface = StudioColors.TextPrimary,
    surfaceVariant = StudioColors.CardSurface,
    onSurfaceVariant = StudioColors.TextSecondary,
    outline = StudioColors.PanelBorder,
    error = StudioColors.MeterRed
)

val StudioMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.SemiBold,
    fontSize = 11.sp,
    color = StudioColors.TextPrimary
)

private val StudioTypography = Typography(
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, color = StudioColors.TextPrimary),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = StudioColors.TextPrimary),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = StudioColors.TextPrimary),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp, color = StudioColors.TextPrimary),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 11.sp, color = StudioColors.TextSecondary),
    labelMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 0.5.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 0.4.sp)
)

@Composable
fun AudioMasterStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StudioDarkColorScheme,
        typography = StudioTypography,
        content = content
    )
}
