package dev.dubr1k.gigaam.audio

import java.io.File
import androidx.annotation.StringRes

internal class RecordingException(@StringRes val messageId: Int) : Exception()

/**
 * Диктофон: пишет звук с микрофона в WAV 16 кГц моно — ровно в том виде,
 * в котором его ждут признаки GigaAM.
 *
 * Интерфейс отделён от Android-класса [MicrophoneRecorder], чтобы состояние
 * записи проверялось на хосте подменой на фейк.
 */
interface Recorder {

    /** Начинает запись в [target]; файл создаётся заново. */
    fun start(target: File)

    /** Останавливает запись и возвращает файл, либо null, если писать нечего. */
    fun stop(): File?

    /** Останавливает запись и удаляет файл. */
    fun cancel()

    /** Сколько секунд уже записано. */
    val seconds: Double

    /** Текущая громкость 0…1 — для индикатора на экране. */
    val level: Float

    fun setPaused(paused: Boolean) {}
    val captureFailed: Boolean get() = false

    val isRecording: Boolean
}
