package dev.dubr1k.gigaam.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.dubr1k.gigaam.core.media.WavFileWriter
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/**
 * Запись с микрофона через [AudioRecord]: 16 кГц, моно, PCM16.
 *
 * Такие параметры выбраны не случайно: это вход GigaAM, поэтому запись идёт в
 * распознавание без пересчёта, а файл занимает около 32 КБ в секунду.
 * Чтение крутится в отдельном потоке, потому что `AudioRecord.read` блокирует
 * вызывающего; экран при этом читает только [seconds] и [level].
 */
class MicrophoneRecorder : Recorder {

    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private var writer: WavFileWriter? = null
    private var target: File? = null
    private val running = AtomicBoolean(false)

    @Volatile
    private var recordedSeconds = 0.0

    @Volatile
    private var currentLevel = 0f

    override val seconds: Double get() = recordedSeconds

    override val level: Float get() = currentLevel

    override val isRecording: Boolean get() = running.get()

    @SuppressLint("MissingPermission")
    override fun start(targetFile: File) {
        check(!running.get()) { "Запись уже идёт" }
        targetFile.parentFile?.mkdirs()

        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        require(minimum > 0) { "Микрофон не поддерживает запись 16 кГц моно" }

        // Буфер вдвое больше минимума: на границе чтения иначе теряются кадры.
        val bufferBytes = max(minimum * 2, SAMPLE_RATE / 5 * 2)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            CHANNEL,
            ENCODING,
            bufferBytes,
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            "Микрофон недоступен: возможно, его занимает другое приложение"
        }

        target = targetFile
        record = recorder
        writer = WavFileWriter(targetFile, sampleRate = SAMPLE_RATE)
        recordedSeconds = 0.0
        currentLevel = 0f
        running.set(true)

        recorder.startRecording()

        thread = Thread({ pump(recorder, checkNotNull(writer)) }, "gigaam-recorder").apply {
            isDaemon = true
            start()
        }
    }

    private fun pump(recorder: AudioRecord, sink: WavFileWriter) {
        val chunk = ShortArray(SAMPLE_RATE / 10) // 0,1 с за чтение
        try {
            while (running.get()) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read <= 0) continue

                sink.append(chunk, read)
                recordedSeconds = sink.seconds()
                currentLevel = peak(chunk, read)
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            runCatching { sink.close() }
        }
    }

    /** Пиковая амплитуда куска: индикатор должен реагировать на голос, а не на средний шум. */
    private fun peak(samples: ShortArray, count: Int): Float {
        var loudest = 0
        for (index in 0 until count) {
            val value = abs(samples[index].toInt())
            if (value > loudest) loudest = value
        }
        return (loudest / 32_768f).coerceIn(0f, 1f)
    }

    override fun stop(): File? {
        if (!running.getAndSet(false)) return null
        thread?.join(STOP_TIMEOUT_MILLIS)
        thread = null
        record = null
        writer = null
        currentLevel = 0f

        val file = target
        target = null
        return file?.takeIf { it.isFile && it.length() > WavFileWriter.HEADER_SIZE }
    }

    override fun cancel() {
        val file = stop() ?: target?.also { target = null } ?: return
        file.delete()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val STOP_TIMEOUT_MILLIS = 2_000L
    }
}
