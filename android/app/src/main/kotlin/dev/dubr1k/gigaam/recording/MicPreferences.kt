package dev.dubr1k.gigaam.recording

import android.content.Context
import android.media.AudioManager
import dev.dubr1k.gigaam.core.media.MicSettings
import dev.dubr1k.gigaam.core.media.MicSource

internal class MicPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("microphone", Context.MODE_PRIVATE)
    val rawSupported = context.getSystemService(AudioManager::class.java)
        ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED).toBoolean()

    fun load(): MicSettings {
        val defaults = MicSettings()
        val saved = prefs.getString("source", null)
        return MicSettings(
            source = MicSource.entries.firstOrNull { it.name == saved && (it != MicSource.RAW || rawSupported) }
                ?: MicSource.AUTO,
            autoGain = prefs.getBoolean("autoGain", defaults.autoGain),
            gainDb = prefs.getInt("gainDb", defaults.gainDb),
            autoThreshold = prefs.getBoolean("autoThreshold", defaults.autoThreshold),
            thresholdDb = prefs.getInt("thresholdDb", defaults.thresholdDb),
        ).bounded()
    }

    fun save(value: MicSettings) {
        prefs.edit().putString("source", value.source.name)
            .putBoolean("autoGain", value.autoGain).putInt("gainDb", value.gainDb)
            .putBoolean("autoThreshold", value.autoThreshold).putInt("thresholdDb", value.thresholdDb)
            .apply()
    }
}