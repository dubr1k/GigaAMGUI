package dev.dubr1k.gigaam.ui.theme

import android.content.Context
import androidx.compose.ui.graphics.Color

/**
 * Настройки оформления на устройстве: акцентный цвет и следование системным
 * динамическим цветам.
 *
 * Хранится в обычных SharedPreferences: настроек две, отдельная библиотека
 * ради них не нужна, а чтение при старте не должно стоить дороже, чем чтение
 * файла.
 */
class AppearanceStore(context: Context) {

    private val preferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** null: пользователь не задал палитру. В старых настройках приоритет имели цвета системы. */
    var accent: AccentPalette?
        get() = if (dynamicColor) null else preferences.getString(KEY_ACCENT, null)?.let(AccentPalette::fromKey)
        set(value) {
            preferences.edit().putString(KEY_ACCENT, value?.key).putBoolean(KEY_DYNAMIC, false).apply()
        }

    /** Использовать цвета обоев (Android 12+), когда они доступны. */
    var dynamicColor: Boolean
        get() = preferences.getBoolean(KEY_DYNAMIC, false)
        set(value) {
            preferences.edit().remove(KEY_ACCENT).putBoolean(KEY_DYNAMIC, value).apply()
        }

    /**
     * Показывать распознанный текст по ходу обработки файла.
     *
     * По умолчанию включено: на длинном файле это единственный признак, что
     * приложение не зависло.
     */
    var streaming: Boolean
        get() = preferences.getBoolean(KEY_STREAMING, true)
        set(value) {
            preferences.edit().putBoolean(KEY_STREAMING, value).apply()
        }

    private companion object {
        const val FILE = "appearance"
        const val KEY_ACCENT = "accent"
        const val KEY_DYNAMIC = "dynamic_color"
        const val KEY_STREAMING = "streaming"
    }
}

/** Палитра акцента для светлой темы: производные цвета считаются от одного. */
internal fun AccentPalette.lightScheme(): androidx.compose.material3.ColorScheme {
    val base = light
    return androidx.compose.material3.lightColorScheme(
        primary = base,
        onPrimary = Color.White,
        primaryContainer = base.mix(Color.White, 0.82f),
        onPrimaryContainer = base.mix(Color.Black, 0.35f),
        secondary = base.mix(Color.Black, 0.12f),
        onSecondary = Color.White,
        secondaryContainer = base.mix(Color.White, 0.86f),
        onSecondaryContainer = base.mix(Color.Black, 0.4f),
        tertiary = base.mix(Color(0xFF7A4BD0), 0.45f),
        surfaceTint = base,
    )
}

/** Палитра акцента для тёмной темы: акцент осветляется, фон остаётся глубоким. */
internal fun AccentPalette.darkScheme(): androidx.compose.material3.ColorScheme {
    val base = dark
    return androidx.compose.material3.darkColorScheme(
        primary = base,
        onPrimary = Color(0xFF1B1B22),
        primaryContainer = base.mix(Color.Black, 0.55f),
        onPrimaryContainer = base.mix(Color.White, 0.75f),
        secondary = base.mix(Color.White, 0.25f),
        onSecondary = Color(0xFF1B1B22),
        secondaryContainer = base.mix(Color.Black, 0.62f),
        onSecondaryContainer = base.mix(Color.White, 0.7f),
        tertiary = base.mix(Color(0xFF9A7BFF), 0.4f),
        surfaceTint = base,
    )
}

/** Смешать цвет с другим: доля — вес второго цвета. */
internal fun Color.mix(other: Color, share: Float): Color {
    val ratio = share.coerceIn(0f, 1f)
    return Color(
        red = red * (1 - ratio) + other.red * ratio,
        green = green * (1 - ratio) + other.green * ratio,
        blue = blue * (1 - ratio) + other.blue * ratio,
        alpha = 1f,
    )
}
