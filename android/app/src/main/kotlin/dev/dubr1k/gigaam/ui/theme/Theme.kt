package dev.dubr1k.gigaam.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Тема приложения.
 *
 * Порядок выбора: системные динамические цвета (если включены и доступны) →
 * выбранная акцентная палитра. Акцент — осознанный выбор пользователя, поэтому
 * по умолчанию он главнее обоев, но системные цвета можно включить.
 */
@Composable
fun GigaAmTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    accent: AccentPalette = AccentPalette.Default,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> accent.darkScheme()
        else -> accent.lightScheme()
    }

    MaterialTheme(colorScheme = colorScheme, content = content)
}
