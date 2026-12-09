package dev.dubr1k.gigaam.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Акцентные палитры приложения.
 *
 * Каждая палитра задана не одним цветом, а парой «светлая/тёмная»: на тёмном
 * фоне насыщенный акцент читается хуже, поэтому для тёмной темы берётся
 * осветлённый вариант. Это не оттенок ради оттенка — иначе кнопки и подписи
 * таймкодов проваливаются по контрасту.
 */
enum class AccentPalette(
    val key: String,
    /** Цвет акцента в светлой теме. */
    val light: Color,
    /** Цвет акцента в тёмной теме. */
    val dark: Color,
) {
    LAVENDER("lavender", Color(0xFF6C5AC4), Color(0xFFB9A9FF)),
    OCEAN("ocean", Color(0xFF1F63C4), Color(0xFF9EC5FF)),
    EMERALD("emerald", Color(0xFF17795A), Color(0xFF7FD8B9)),
    SUNSET("sunset", Color(0xFFB04A12), Color(0xFFFFB38A)),
    CHERRY("cherry", Color(0xFFA02D62), Color(0xFFFFA6CE)),
    GRAPHITE("graphite", Color(0xFF45505E), Color(0xFFB8C4D4)),
    ;

    companion object {
        val Default: AccentPalette = LAVENDER

        fun fromKey(key: String?): AccentPalette =
            entries.firstOrNull { it.key == key } ?: Default
    }
}
