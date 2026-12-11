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

    private companion object {
        const val KEY = "enabled"
    }
}
