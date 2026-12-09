package com.lans.chat.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * 品牌配色：青蓝主色。
 *
 * 只在 Android 12 以下（没有动态取色）时生效；12+ 交给壁纸取色，
 * 否则用户在系统里换了主题、这里硬顶着，会显得不跟手。
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF0E7490),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFF0EE),
    onPrimaryContainer = Color(0xFF08383E),
    secondary = Color(0xFF4A6570),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE7EC),
    onSecondaryContainer = Color(0xFF10262E),
    background = Color(0xFFF6F8F9),
    onBackground = Color(0xFF101820),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF101820),
    surfaceVariant = Color(0xFFE6EBEF),
    onSurfaceVariant = Color(0xFF5C6A75),
    outline = Color(0xFFC3CDD4),
    error = Color(0xFFB42318),
    onError = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4FD1C5),
    onPrimary = Color(0xFF042F2E),
    primaryContainer = Color(0xFF123C3C),
    onPrimaryContainer = Color(0xFFA9E7E1),
    secondary = Color(0xFF8FB0BC),
    onSecondary = Color(0xFF0B1E24),
    secondaryContainer = Color(0xFF233840),
    onSecondaryContainer = Color(0xFFCFE3EA),
    background = Color(0xFF0B1216),
    onBackground = Color(0xFFE7EEF3),
    surface = Color(0xFF151D24),
    onSurface = Color(0xFFE7EEF3),
    surfaceVariant = Color(0xFF202B33),
    onSurfaceVariant = Color(0xFF9DACB8),
    outline = Color(0xFF3A4852),
    error = Color(0xFFF28B8B),
    onError = Color(0xFF3B0A0A),
)

@Composable
fun LanChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
