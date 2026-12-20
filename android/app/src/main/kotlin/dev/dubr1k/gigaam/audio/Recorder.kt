package dev.dubr1k.gigaam.audio

import androidx.annotation.StringRes
import java.io.File

internal class RecordingException(@StringRes val messageId: Int) : Exception()

/**
 * Слушатель PCM16 (моно, 16 кГц), вызываемый **после** записи чанка в WAV.
 *
 * [pcm16] — отдельная копия для получателя (не рабочий буфер чтения потока записи),
 * [startSample] — счётчик отсчётов записанного WAV без учёта пауз.
 */
fun interface PcmListener {
    fun onPcm(startSample: Long, pcm16: ShortArray, count: Int)
}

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

    /** Пробный захват в память, без WAV и черновика. */
    fun startPreview() { throw UnsupportedOperationException() }

    /** Останавливает запись и возвращает файл, либо null, если писать нечего. */
    fun stop(): File?

    /** Останавливает запись и удаляет файл. */
    fun cancel()

    /** Сколько секунд уже записано. */
    val seconds: Double

    /** Сколько отсчётов уже записано в WAV (без пауз). */
    val recordedSamples: Long get() = (seconds * 16_000.0).toLong()

    /** Текущая громкость 0…1 — для индикатора на экране. */
    val level: Float

    fun setPaused(paused: Boolean) {}
    fun setPcmListener(listener: PcmListener?) {}
    val captureFailed: Boolean get() = false

    val isRecording: Boolean
}
