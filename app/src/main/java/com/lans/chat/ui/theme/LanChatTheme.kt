package com.lans.chat.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 终端配色：荧光绿 + 琥珀，永远深色。
 *
 * 刻意**不提供**浅色方案与壁纸动态取色：
 * 这套界面的辨识度来自「它就是一块终端」，一旦跟随系统变成白底，
 * 绿字配黑白面板就只是脏，不是风格。宁可全应用固定深色。
 *
 * 次要文字用比暗线更亮的绿灰（#6E9E82），保证在 #05100A 上仍看得清。
 */
private val TermColors = darkColorScheme(
    primary = Color(0xFF35E07A),
    onPrimary = Color(0xFF04120A),
    primaryContainer = Color(0xFF10251A),
    onPrimaryContainer = Color(0xFF7BF0AC),
    secondary = Color(0xFFE5B04A),
    onSecondary = Color(0xFF1A1204),
    secondaryContainer = Color(0xFF2A2010),
    onSecondaryContainer = Color(0xFFF0CE8C),
    tertiary = Color(0xFF6E9E82),
    onTertiary = Color(0xFF04120A),
    background = Color(0xFF05100A),
    onBackground = Color(0xFFC2F5D4),
    surface = Color(0xFF0A1710),
    onSurface = Color(0xFFC2F5D4),
    surfaceVariant = Color(0xFF10251A),
    onSurfaceVariant = Color(0xFF6E9E82),
    outline = Color(0xFF1E3B2A),
    outlineVariant = Color(0xFF16291E),
    error = Color(0xFFFF6B5A),
    onError = Color(0xFF200806),
    errorContainer = Color(0xFF2A1210),
    onErrorContainer = Color(0xFFFFB4A8),
)

/** 全局等宽：终端界面的对齐（时间戳、进度条、提示符）全靠它。 */
private fun termTypography(): Typography {
    val mono = FontFamily.Monospace
    val base = Typography()
    fun size(size: Int, weight: FontWeight = FontWeight.Normal) = androidx.compose.ui.text.TextStyle(
        fontFamily = mono,
        fontSize = size.sp,
        lineHeight = (size * 1.45).sp,
        letterSpacing = 0.sp,
        fontWeight = weight,
    )
    return base.copy(
        displaySmall = size(28, FontWeight.Medium),
        headlineMedium = size(22, FontWeight.Medium),
        headlineSmall = size(18, FontWeight.Medium),
        titleLarge = size(16, FontWeight.Medium),
        titleMedium = size(14, FontWeight.Medium),
        titleSmall = size(13, FontWeight.Medium),
        bodyLarge = size(14),
        bodyMedium = size(13),
        bodySmall = size(11),
        labelLarge = size(12, FontWeight.Medium),
        labelMedium = size(11),
        labelSmall = size(10),
    )
}

private val TermTypography = termTypography()

/** 终端里所有「面」的边框宽度。 */
val TermStroke = 1

@Composable
fun LanChatTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TermColors,
        typography = TermTypography,
        content = content,
    )
}