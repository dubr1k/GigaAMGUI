package dev.dubr1k.gigaam.ui.theme

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/**
 * Настройки оформления на устройстве: акцентный цвет, следование системным
 * динамическим цветам, потоковый вывод и масштаб текста стенограммы.
 *
 * Хранится в обычных SharedPreferences: настроек немного, отдельная библиотека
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

    /**
     * Расшифровывать речь с микрофона в реальном времени (Live).
     * По умолчанию выключено (обычный диктофон). Не влияет на [streaming] для готовых файлов.
     */
    var liveRecordMode: Boolean
        get() = preferences.getBoolean(KEY_LIVE_RECORD_MODE, false)
        set(value) {
            preferences.edit().putBoolean(KEY_LIVE_RECORD_MODE, value).apply()
        }

    /**
     * Масштаб текста стенограммы и живого вывода в процентах относительно
     * системного шрифта. Не влияет на экспорт и остальной интерфейс.
     */
    var transcriptScalePercent: Int
        get() = normalizeTranscriptScalePercent(
            runCatching {
                preferences.getInt(KEY_TRANSCRIPT_SCALE_PERCENT, DEFAULT_TRANSCRIPT_SCALE_PERCENT)
            }.getOrDefault(DEFAULT_TRANSCRIPT_SCALE_PERCENT),
        )
        set(value) {
            preferences.edit()
                .putInt(KEY_TRANSCRIPT_SCALE_PERCENT, normalizeTranscriptScalePercent(value))
                .apply()
        }

    /** Сбросить масштаб текста стенограммы на значение по умолчанию (100%). */
    fun resetTranscriptScale(): Int {
        transcriptScalePercent = DEFAULT_TRANSCRIPT_SCALE_PERCENT
        return DEFAULT_TRANSCRIPT_SCALE_PERCENT
    }

    companion object {
        const val DEFAULT_TRANSCRIPT_SCALE_PERCENT = 100
        val TRANSCRIPT_SCALE_STEPS: List<Int> = listOf(85, 100, 115, 125, 150, 175, 200)
        const val KEY_TRANSCRIPT_SCALE_PERCENT = "transcript_scale_percent"

        /**
         * Приводит произвольное значение к ближайшему допустимому шагу масштаба.
         * Неположительные значения считаются повреждёнными и сбрасываются в 100%.
         */
        fun normalizeTranscriptScalePercent(value: Int): Int {
            if (value <= 0) return DEFAULT_TRANSCRIPT_SCALE_PERCENT
            if (value in TRANSCRIPT_SCALE_STEPS) return value
            if (value < TRANSCRIPT_SCALE_STEPS.first()) return TRANSCRIPT_SCALE_STEPS.first()
            if (value > TRANSCRIPT_SCALE_STEPS.last()) return TRANSCRIPT_SCALE_STEPS.last()
            return TRANSCRIPT_SCALE_STEPS.minBy { abs(it - value) }
        }

        internal const val FILE = "appearance"
        private const val KEY_ACCENT = "accent"
        private const val KEY_DYNAMIC = "dynamic_color"
        private const val KEY_STREAMING = "streaming"
        private const val KEY_LIVE_RECORD_MODE = "live_record_mode"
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
