package dev.dubr1k.gigaam.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.media.MicSource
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
 *
 * Опциональный [PcmListener] получает копии чанков **после** записи в WAV из
 * предвыделенного кольцевого буфера — поток записи никогда не ждёт распознавания
 * и не передаёт изменяемый массив чтения наружу.
 */
class MicrophoneRecorder(
    private val source: () -> MicSource = { MicSource.AUTO },
) : Recorder {

    private var thread: Thread? = null
    @Volatile private var record: AudioRecord? = null
    private val captureLock = Any()
    @Volatile private var generation = 0L
    @Volatile private var paused = false
    @Volatile private var captureFailure: Exception? = null
    @Volatile private var pcmListener: PcmListener? = null
    private var target: File? = null
    private val running = AtomicBoolean(false)

    @Volatile
    private var recordedSeconds = 0.0

    @Volatile
    private var writtenSamples = 0L

    @Volatile
    private var currentLevel = 0f

    override val captureFailed get() = captureFailure != null

    override fun setPcmListener(listener: PcmListener?) {
        pcmListener = listener
    }

    override fun setPaused(paused: Boolean) {
        val input = record ?: return
        if (this.paused == paused) return
        if (paused) {
            synchronized(captureLock) {
                this.paused = true
                generation++
                currentLevel = 0f
            }
            input.stop()
        } else {
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            this.paused = false
        }
    }

    override val seconds: Double get() = recordedSeconds

    override val recordedSamples: Long get() = writtenSamples

    override val level: Float get() = currentLevel

    override val isRecording: Boolean get() = running.get()

    override fun start(target: File) = begin(target)

    override fun startPreview() = begin(null)

    @SuppressLint("MissingPermission")
    private fun begin(targetFile: File?) {
        check(!running.get()) { "Запись уже идёт" }
        targetFile?.parentFile?.mkdirs()

        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minimum <= 0) throw RecordingException(R.string.recording_unsupported_format)

        // Буфер вдвое больше минимума: на границе чтения иначе теряются кадры.
        val bufferBytes = max(minimum * 2, SAMPLE_RATE / 5 * 2)
        val candidates = when (source()) {
            MicSource.AUTO -> listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            MicSource.MIC -> listOf(MediaRecorder.AudioSource.MIC)
            MicSource.RECOGNITION -> listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            MicSource.RAW -> listOf(MediaRecorder.AudioSource.UNPROCESSED)
        }
        val recorder = candidates.firstNotNullOfOrNull { mode ->
            var candidate: AudioRecord? = null
            try {
                val input = AudioRecord(mode, SAMPLE_RATE, CHANNEL, ENCODING, bufferBytes)
                candidate = input
                check(input.state == AudioRecord.STATE_INITIALIZED)
                input.startRecording()
                check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                input
            } catch (_: RuntimeException) {
                candidate?.release()
                null
            }
        } ?: throw RecordingException(R.string.recording_mic_unavailable)

        var sink: WavFileWriter? = null
        try {
            val output = targetFile?.let { WavFileWriter(it, sampleRate = SAMPLE_RATE) }
            sink = output
            target = targetFile
            record = recorder
            recordedSeconds = 0.0
            writtenSamples = 0L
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
            targetFile?.delete()
            target = null
            record = null
            throw error
        }
    }

    private fun pump(recorder: AudioRecord, sink: WavFileWriter?) {
        val chunkSize = SAMPLE_RATE / 10 // 0,1 с за чтение
        val chunk = ShortArray(chunkSize)
        // Заранее выделенный ограниченный кольцевой пул копий для Live:
        // рабочий массив чтения никогда не передаётся в поток распознавания.
        val handoffPool = Array(HANDOFF_POOL_SLOTS) { ShortArray(chunkSize) }
        var handoffSlot = 0
        try {
            sink.use {
                while (running.get() && record === recorder) {
                    val before = generation
                    if (paused) {
                        Thread.sleep(50)
                        continue
                    }
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (paused || before != generation) continue
                    if (read < 0 && !running.get()) break
                    if (read < 0) throw RecordingException(R.string.recording_read_failed)
                    if (read == 0) continue

                    synchronized(captureLock) {
                        if (record !== recorder || paused || before != generation) return@synchronized
                        val chunkStartSample = writtenSamples
                        // Сначала обязательно пишем в WAV — распознавание не может заблокировать запись.
                        sink?.append(chunk, read)
                        writtenSamples = chunkStartSample + read.toLong()
                        recordedSeconds = writtenSamples.toDouble() / SAMPLE_RATE
                        currentLevel = peak(chunk, read)

                        val listener = pcmListener
                        if (listener != null) {
                            val copy = handoffPool[handoffSlot]
                            handoffSlot = (handoffSlot + 1) % HANDOFF_POOL_SLOTS
                            System.arraycopy(chunk, 0, copy, 0, read)
                            runCatching { listener.onPcm(chunkStartSample, copy, read) }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            if (record === recorder) captureFailure = error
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
        // В пробе нет WAV. Отделяем старый вход до асинхронного stop(),
        // чтобы запоздавший read() не попал в новый сеанс после закрытия панели.
        if (target == null) {
            val input = record ?: return
            synchronized(captureLock) {
                running.set(false)
                generation++
                record = null
                currentLevel = 0f
            }
            val reader = thread
            thread = null
            kotlin.concurrent.thread(name = "mic-preview-close", isDaemon = true) {
                try {
                    runCatching { input.stop() }
                    reader?.join(1500L)
                } finally { input.release() }
            }
            return
        }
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
        val file = target ?: return null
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
        const val HANDOFF_POOL_SLOTS = 8
    }
}
