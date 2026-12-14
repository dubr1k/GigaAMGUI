package dev.dubr1k.gigaam.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.dubr1k.gigaam.R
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
    @Volatile private var paused = false
    @Volatile private var captureFailure: Exception? = null
    private var target: File? = null
    private val running = AtomicBoolean(false)

    @Volatile
    private var recordedSeconds = 0.0

    @Volatile
    private var currentLevel = 0f

    override val captureFailed get() = captureFailure != null

    override fun setPaused(paused: Boolean) {
        val input = record ?: return
        if (this.paused == paused) return
        if (paused) {
            this.paused = true
            input.stop()
            currentLevel = 0f
        } else {
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            this.paused = false
        }
    }

    override val seconds: Double get() = recordedSeconds

    override val level: Float get() = currentLevel

    override val isRecording: Boolean get() = running.get()

    @SuppressLint("MissingPermission")
    override fun start(targetFile: File) {
        check(!running.get()) { "Запись уже идёт" }
        targetFile.parentFile?.mkdirs()

        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minimum <= 0) throw RecordingException(R.string.recording_unsupported_format)

        // Буфер вдвое больше минимума: на границе чтения иначе теряются кадры.
        val bufferBytes = max(minimum * 2, SAMPLE_RATE / 5 * 2)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            CHANNEL,
            ENCODING,
            bufferBytes,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw RecordingException(R.string.recording_mic_unavailable)
        }

        var sink: WavFileWriter? = null
        try {
            val output = WavFileWriter(targetFile, sampleRate = SAMPLE_RATE)
            sink = output
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw RecordingException(R.string.recording_mic_unavailable)
            }
            target = targetFile
            record = recorder
            recordedSeconds = 0.0
            currentLevel = 0f
            paused = false
            captureFailure = null
            running.set(true)
            thread = Thread({ pump(recorder, output) }, "gigaam-recorder").apply {
                isDaemon = true
                start()
            }
        } catch (error: Exception) {
            running.set(false)
            runCatching { sink?.close() }
            recorder.release()
            targetFile.delete()
            target = null
            record = null
            throw error
        }
    }

    private fun pump(recorder: AudioRecord, sink: WavFileWriter) {
        val chunk = ShortArray(SAMPLE_RATE / 10) // 0,1 с за чтение
        try {
            sink.use {
                while (running.get()) {
                    if (paused) {
                        Thread.sleep(50)
                        continue
                    }
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (paused) continue
                    if (read < 0 && !running.get()) break
                    if (read < 0) throw RecordingException(R.string.recording_read_failed)
                    if (read == 0) continue
                    sink.append(chunk, read)
                    recordedSeconds = sink.seconds()
                    currentLevel = peak(chunk, read)
                }
            }
        } catch (error: Exception) {
            captureFailure = error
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

    override fun stop(): File? = finish(discard = false)

    override fun cancel() {
        finish(discard = true)
    }

    private fun finish(discard: Boolean): File? {
        if (!running.getAndSet(false)) return null
        // Unblock read before joining. Never hand off a WAV while its header is still being written.
        runCatching { record?.stop() }
        thread?.join()
        thread = null
        record?.release()
        record = null
        currentLevel = 0f
        val file = checkNotNull(target)
        target = null
        val failure = captureFailure
        if (discard || file.length() <= WavFileWriter.HEADER_SIZE) {
            file.delete()
            if (!discard && failure != null) throw failure
            return null
        }
        return file
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }
}
