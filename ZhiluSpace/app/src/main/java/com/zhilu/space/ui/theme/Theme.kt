package com.zhilu.space.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Forest = Color(0xFF20584D)
val Ink = Color(0xFF203C35)
val Muted = Color(0xFF65766D)
val Canvas = Color(0xFFF7F8F2)
val Mint = Color(0xFFE5EFE5)
val Peach = Color(0xFFFFE3CD)
val SoftOutline = Color(0xFFE4E9E0)

private val Colors = lightColorScheme(
    primary = Forest,
    onPrimary = Color.White,
    primaryContainer = Mint,
    onPrimaryContainer = Ink,
    secondary = Color(0xFF8A6945),
    onSecondary = Color.White,
    secondaryContainer = Peach,
    onSecondaryContainer = Color(0xFF674325),
    tertiary = Color(0xFFBD6C53),
    background = Canvas,
    onBackground = Ink,
    surface = Color.White,
    onSurface = Ink,
    surfaceVariant = Color(0xFFEEF1E9),
    onSurfaceVariant = Muted,
    outline = Color(0xFFA8B5AB),
    outlineVariant = SoftOutline,
)

private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
)

private val Type = Typography(
    headlineLarge = text(30, 40, FontWeight.Bold), headlineMedium = text(26, 36, FontWeight.Bold),
    headlineSmall = text(23, 33, FontWeight.Bold), titleLarge = text(21, 30, FontWeight.Bold),
    titleMedium = text(17, 25, FontWeight.SemiBold), titleSmall = text(15, 23, FontWeight.SemiBold),
    bodyLarge = text(16, 26), bodyMedium = text(14, 22), bodySmall = text(12, 19),
    labelLarge = text(14, 20, FontWeight.SemiBold), labelMedium = text(12, 18, FontWeight.Medium),
    labelSmall = text(10, 15, FontWeight.Medium),
)

/** 学习日历热力图的 5 档颜色（0 分钟 → 很多） */
val HeatLevels = listOf(
    Color(0xFFF0F3EB), Color(0xFFD6E7D8), Color(0xFF9BC8AD), Color(0xFF579777), Forest,
)

@Composable
fun ZhiluTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Colors, typography = Type,
        shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(30.dp)),
        content = content,
    )
}
