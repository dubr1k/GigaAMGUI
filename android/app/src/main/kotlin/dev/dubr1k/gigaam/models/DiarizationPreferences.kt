package dev.dubr1k.gigaam.models

import android.content.Context

/** Включена ли диаризация: без моделей она молча не работает, поэтому флаг отдельный. */
class DiarizationPreferences(context: Context) {

    private val preferences =
        context.applicationContext.getSharedPreferences("diarization", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = preferences.getBoolean(KEY, false)
        set(value) {
            preferences.edit().putBoolean(KEY, value).apply()
        }

    /** Ноль — автоматическое определение, положительное значение — цель кластеризации. */
    var speakerCount: Int
        get() = preferences.getInt("speaker_count", 0).coerceIn(0, MAX_SPEAKERS)
        set(value) {
            require(value in 0..MAX_SPEAKERS)
            preferences.edit().putInt("speaker_count", value).apply()
        }

    companion object {
        const val MAX_SPEAKERS = 20
        const val KEY = "enabled"
    }
}
