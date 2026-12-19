package dev.dubr1k.gigaam.recording

import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.media.WavDecoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Событие распознавания в Live: новая ревизия с тем же `(sessionId, id)`
 * заменяет предыдущую версию той же фразы.
 *
 * `startSample` / `endSample` соответствуют отсчётам записанного WAV (16 кГц,
 * без времени пауз).
 */
data class LivePhrase(
    val sessionId: String,
    val id: Int,
    val revision: Int,
    val startSample: Long,
    val endSample: Long,
    val text: String,
    val isFinal: Boolean,
    val words: List<TimedWord> = emptyList(),
)

/** Участок записи, пропущенный из-за отставания устройства и подлежащий доработке из WAV. */
data class MissedInterval(
    val startSample: Long,
    val endSample: Long,
)

/** Результат распознавания одного ограниченного окна Live (без перечитывания всего WAV). */
data class LiveWindowOutput(
    val text: String,
    val words: List<TimedWord> = emptyList(),
)

fun interface LiveWindowRecognizer {
    fun recognize(samples: FloatArray, startSample: Long): LiveWindowOutput
}

data class LiveRecognitionSnapshot(
    val sessionId: String = "",
    val confirmed: List<LivePhrase> = emptyList(),
    val draft: LivePhrase? = null,
    val lagMs: Long = 0L,
    val warning: String? = null,
    val missedIntervals: List<MissedInterval> = emptyList(),
) {
    /** Упорядоченные фразы без дублей: финальные + активный черновик (если есть). */
    val allPhrases: List<LivePhrase>
        get() = if (draft != null) confirmed + draft else confirmed

    fun toTranscript(durationSeconds: Double): Transcript {
        val segments = confirmed
            .filter { it.text.isNotBlank() }
            .sortedBy { it.startSample }
            .map { phrase ->
                TranscriptSegment(
                    startSeconds = phrase.startSample.toDouble() / LiveRecognition.SAMPLE_RATE,
                    endSeconds = maxOf(phrase.endSample, phrase.startSample + 1L).toDouble() / LiveRecognition.SAMPLE_RATE,
                    text = phrase.text,
                    words = phrase.words,
                )
            }
        return Transcript(
            segments = segments,
            durationSeconds = maxOf(durationSeconds, segments.lastOrNull()?.endSeconds ?: 0.0),
        )
    }
}

/**
 * Потоковое Live-распознавание с микрофона на Android.
 *
 * Контракт:
 * - [offer] не блокирует поток записи микрофона (ограниченная очередь копий).
 * - При отставании реже обновляет черновик, сообщает [LiveRecognitionSnapshot.lagMs]
 *   и записывает пропущенные интервалы для доработки из сохранённого WAV.
 * - При сбое модели продолжает запись с предупреждением, не роняя диктофон.
 * - [pause] закрывает текущий речевой интервал; во время паузы новые отсчёты не
 *   принимаются.
 * - [finish] дорабатывает финальный короткий хвост и пропуски после сохранения WAV.
 * - [cancel] немедленно сбрасывает сессию: запоздалые события прежней сессии игнорируются.
 */
class LiveRecognition(
    private val recognizer: LiveWindowRecognizer,
    val sessionId: String = UUID.randomUUID().toString(),
    private val sampleRate: Int = SAMPLE_RATE,
    private val silenceFinalMs: Long = DEFAULT_SILENCE_FINAL_MS,
    private val maxWindowMs: Long = DEFAULT_MAX_WINDOW_MS,
    private val overlapMs: Long = DEFAULT_OVERLAP_MS,
    private val draftIntervalMs: Long = DEFAULT_DRAFT_INTERVAL_MS,
    private val maxQueuedChunks: Int = DEFAULT_MAX_QUEUED_CHUNKS,
    private val speechRmsThreshold: Float = DEFAULT_SPEECH_RMS_THRESHOLD,
    private val onPhrase: ((LivePhrase) -> Unit)? = null,
) {
    private sealed interface Command {
        class Audio(val startSample: Long, val pcm: ShortArray, val count: Int) : Command
        data object Pause : Command
        data object Resume : Command
        data object Finish : Command
    }

    private val queue = ArrayBlockingQueue<Command>(maxQueuedChunks)
    private val paused = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val latestOfferedSample = AtomicLong(0L)
    private val lastProcessedSample = AtomicLong(0L)
    private val nextPhraseId = AtomicInteger(1)

    private val _snapshot = MutableStateFlow(LiveRecognitionSnapshot(sessionId = sessionId))
    val snapshot: StateFlow<LiveRecognitionSnapshot> = _snapshot.asStateFlow()

    private val confirmedPhrases = LinkedHashMap<Int, LivePhrase>()
    private val missed = mutableListOf<MissedInterval>()
    private var currentDraft: LivePhrase? = null
    private var currentWarning: String? = null

    private val worker: Thread = Thread(::runLoop, "gigaam-live-$sessionId").apply {
        isDaemon = true
        start()
    }

    /**
     * Неблокирующая подача PCM16 (моно, 16 кГц) после записи в WAV.
     * Входной массив копируется в свой буфер (не удерживается ссылка на буфер чтения).
     */
    fun offer(startSample: Long, pcm16: ShortArray, count: Int) {
        if (count <= 0 || cancelled.get() || finished.get() || paused.get()) return
        val safeCount = minOf(count, pcm16.size)
        val endSample = startSample + safeCount.toLong()
        latestOfferedSample.set(maxOf(latestOfferedSample.get(), endSample))
        val copy = ShortArray(safeCount)
        System.arraycopy(pcm16, 0, copy, 0, safeCount)

        if (!queue.offer(Command.Audio(startSample, copy, safeCount))) {
            recordMissed(startSample, endSample)
            updateLagState()
        }
    }

    fun pause() {
        if (cancelled.get() || finished.get()) return
        if (paused.compareAndSet(false, true)) {
            queue.offer(Command.Pause)
        }
    }

    fun resume() {
        if (cancelled.get() || finished.get()) return
        if (paused.compareAndSet(true, false)) {
            queue.offer(Command.Resume)
        }
    }

    /**
     * Вызывается **после** закрытия и сохранения WAV: дорабатывает последний
     * речевой хвост (включая короткую финальную фразу) и пропущенные интервалы.
     */
    fun finish(savedWav: File? = null): List<LivePhrase> {
        if (cancelled.get()) return emptyList()
        if (finished.compareAndSet(false, true)) {
            while (!queue.offer(Command.Finish) && !cancelled.get()) {
                // Освобождаем один элемент, если очередь забита, записав его как пропуск.
                val dropped = queue.poll()
                if (dropped is Command.Audio) {
                    recordMissed(dropped.startSample, dropped.startSample + dropped.count)
                }
            }
        }
        worker.join(FINISH_JOIN_TIMEOUT_MS)
        if (!cancelled.get() && savedWav != null && savedWav.isFile) {
            fillMissedIntervalsFromWav(savedWav)
        }
        return synchronized(this) {
            if (cancelled.get()) emptyList()
            else confirmedPhrases.values.sortedBy { it.startSample }
        }
    }

    fun cancel() {
        cancelled.set(true)
        finished.set(true)
        queue.clear()
        worker.interrupt()
        worker.join(CANCEL_JOIN_TIMEOUT_MS)
        synchronized(this) {
            confirmedPhrases.clear()
            currentDraft = null
            missed.clear()
            publishSnapshotLocked()
        }
    }

    private fun runLoop() {
        val windowSamples = ArrayList<Float>(sampleRate * 10)
        var windowStartSample = -1L
        var activePhraseId = -1
        var activeRevision = 0
        var lastSpeechSample = -1L
        var lastDraftEvalSample = -1L
        var activeSpeech = false

        val silenceFinalSamples = (silenceFinalMs * sampleRate) / 1000L
        val maxWindowSamples = (maxWindowMs * sampleRate) / 1000L
        val overlapSamples = (overlapMs * sampleRate) / 1000L
        val baseDraftIntervalSamples = (draftIntervalMs * sampleRate) / 1000L

        fun resetWindow(keepOverlap: Boolean) {
            if (keepOverlap && windowSamples.size > overlapSamples && overlapSamples > 0) {
                val keepCount = overlapSamples.toInt()
                val dropCount = windowSamples.size - keepCount
                val tail = windowSamples.subList(dropCount, windowSamples.size).toList()
                windowSamples.clear()
                windowSamples.addAll(tail)
                windowStartSample += dropCount.toLong()
            } else {
                windowSamples.clear()
                windowStartSample = -1L
            }
            activePhraseId = -1
            activeRevision = 0
            activeSpeech = false
            lastSpeechSample = -1L
            lastDraftEvalSample = -1L
        }

        fun evaluateWindow(isFinal: Boolean, keepOverlapAfterFinal: Boolean = false) {
            if (cancelled.get() || windowSamples.isEmpty() || windowStartSample < 0L) {
                if (isFinal) resetWindow(keepOverlap = false)
                return
            }
            val pcm = FloatArray(windowSamples.size) { windowSamples[it] }
            val start = windowStartSample
            val end = start + pcm.size.toLong()
            if (activePhraseId < 0) {
                activePhraseId = nextPhraseId.getAndIncrement()
                activeRevision = 0
            }
            val output = try {
                recognizer.recognize(pcm, start)
            } catch (err: Exception) {
                if (!cancelled.get()) {
                    synchronized(this) {
                        currentWarning = err.message?.ifBlank { null } ?: "Ошибка Live-распознавания"
                        publishSnapshotLocked()
                    }
                }
                if (isFinal) resetWindow(keepOverlap = false)
                return
            }

            if (cancelled.get()) return
            val cleanText = output.text.trim()
            if (cleanText.isNotEmpty()) {
                activeRevision += 1
                val phrase = LivePhrase(
                    sessionId = sessionId,
                    id = activePhraseId,
                    revision = activeRevision,
                    startSample = start,
                    endSample = end,
                    text = cleanText,
                    isFinal = isFinal,
                    words = shiftWords(output.words, start, end, cleanText.length),
                )
                applyPhrase(phrase)
            } else if (isFinal) {
                // Сбросить пустой черновик, если финальный прогон оказался тишиной.
                synchronized(this) {
                    if (currentDraft?.id == activePhraseId) {
                        currentDraft = null
                        publishSnapshotLocked()
                    }
                }
            }
            if (isFinal) {
                resetWindow(keepOverlap = keepOverlapAfterFinal)
            }
        }

        try {
            while (!cancelled.get()) {
                val cmd = queue.poll(50, TimeUnit.MILLISECONDS) ?: continue
                when (cmd) {
                    is Command.Audio -> {
                        val endSample = cmd.startSample + cmd.count.toLong()
                        lastProcessedSample.set(maxOf(lastProcessedSample.get(), endSample))
                        val rms = computeRms(cmd.pcm, cmd.count)
                        val hasSpeech = rms >= speechRmsThreshold

                        if (!activeSpeech) {
                            if (hasSpeech) {
                                activeSpeech = true
                                windowStartSample = cmd.startSample
                                lastSpeechSample = endSample
                                lastDraftEvalSample = cmd.startSample
                                appendPcm(windowSamples, cmd.pcm, cmd.count)
                            }
                        } else {
                            // Если был пропуск (разрыв отсчётов), закрываем текущее окно до разрыва.
                            val expectedNext = windowStartSample + windowSamples.size.toLong()
                            if (cmd.startSample > expectedNext + sampleRate / 4) {
                                evaluateWindow(isFinal = true, keepOverlapAfterFinal = false)
                                if (hasSpeech) {
                                    activeSpeech = true
                                    windowStartSample = cmd.startSample
                                    lastSpeechSample = endSample
                                    lastDraftEvalSample = cmd.startSample
                                    appendPcm(windowSamples, cmd.pcm, cmd.count)
                                }
                                updateLagState()
                                continue
                            }

                            appendPcm(windowSamples, cmd.pcm, cmd.count)
                            if (hasSpeech) lastSpeechSample = endSample

                            val lagSamples = (latestOfferedSample.get() - lastProcessedSample.get()).coerceAtLeast(0L)
                            val lagMs = (lagSamples * 1000L) / sampleRate
                            // При отставании реже обновляем черновик (экономим CPU).
                            val effectiveDraftStep = when {
                                lagMs > 3000L -> baseDraftIntervalSamples * 4
                                lagMs > 1000L -> baseDraftIntervalSamples * 2
                                else -> baseDraftIntervalSamples
                            }

                            val silenceTail = endSample - lastSpeechSample
                            val windowLen = windowSamples.size.toLong()
                            when {
                                silenceTail >= silenceFinalSamples -> {
                                    evaluateWindow(isFinal = true, keepOverlapAfterFinal = false)
                                }

                                windowLen >= maxWindowSamples -> {
                                    evaluateWindow(isFinal = true, keepOverlapAfterFinal = true)
                                }

                                endSample - lastDraftEvalSample >= effectiveDraftStep -> {
                                    lastDraftEvalSample = endSample
                                    evaluateWindow(isFinal = false)
                                }
                            }
                        }
                        updateLagState()
                    }

                    Command.Pause -> {
                        // На паузе завершаем текущий речевой интервал.
                        if (activeSpeech) {
                            evaluateWindow(isFinal = true, keepOverlapAfterFinal = false)
                        }
                    }

                    Command.Resume -> Unit

                    Command.Finish -> {
                        if (activeSpeech && windowSamples.isNotEmpty()) {
                            evaluateWindow(isFinal = true, keepOverlapAfterFinal = false)
                        }
                        break
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Завершение по cancel().
        }
    }

    private fun fillMissedIntervalsFromWav(wavFile: File) {
        val pendingMissed = synchronized(this) {
            val copy = mergeIntervals(missed)
            missed.clear()
            copy
        }
        if (pendingMissed.isEmpty()) return

        for (interval in pendingMissed) {
            if (cancelled.get()) return
            val samples = readWavSlice(wavFile, interval.startSample, interval.endSample) ?: continue
            if (samples.isEmpty()) continue
            val output = runCatching { recognizer.recognize(samples, interval.startSample) }.getOrNull() ?: continue
            val text = output.text.trim()
            if (text.isEmpty()) continue
            val id = nextPhraseId.getAndIncrement()
            applyPhrase(
                LivePhrase(
                    sessionId = sessionId,
                    id = id,
                    revision = 1,
                    startSample = interval.startSample,
                    endSample = interval.endSample,
                    text = text,
                    isFinal = true,
                    words = shiftWords(output.words, interval.startSample, interval.endSample, text.length),
                ),
            )
        }
        synchronized(this) { publishSnapshotLocked() }
    }

    private fun applyPhrase(phrase: LivePhrase) {
        if (cancelled.get() || phrase.sessionId != sessionId) return
        synchronized(this) {
            if (cancelled.get()) return
            if (phrase.isFinal) {
                confirmedPhrases[phrase.id] = phrase
                if (currentDraft?.id == phrase.id) {
                    currentDraft = null
                }
            } else {
                // Игнорируем устаревшие ревизии или уже финализированную фразу.
                if (phrase.id in confirmedPhrases) return
                val prev = currentDraft
                if (prev != null && prev.id == phrase.id && phrase.revision <= prev.revision) return
                currentDraft = phrase
            }
            publishSnapshotLocked()
        }
        onPhrase?.invoke(phrase)
    }

    private fun recordMissed(startSample: Long, endSample: Long) {
        if (endSample <= startSample) return
        synchronized(this) {
            missed.add(MissedInterval(startSample, endSample))
            publishSnapshotLocked()
        }
    }

    private fun updateLagState() {
        synchronized(this) { publishSnapshotLocked() }
    }

    private fun publishSnapshotLocked() {
        val lagSamples = (latestOfferedSample.get() - lastProcessedSample.get()).coerceAtLeast(0L)
        val lagMs = (lagSamples * 1000L) / sampleRate
        _snapshot.value = LiveRecognitionSnapshot(
            sessionId = sessionId,
            confirmed = confirmedPhrases.values.sortedBy { it.startSample },
            draft = currentDraft,
            lagMs = lagMs,
            warning = currentWarning,
            missedIntervals = missed.toList(),
        )
    }

    private fun shiftWords(
        words: List<TimedWord>,
        startSample: Long,
        endSample: Long,
        textLength: Int,
    ): List<TimedWord> {
        if (words.isEmpty()) return emptyList()
        val baseMs = (startSample * 1000.0 / sampleRate).roundToLong()
        val endMs = (endSample * 1000.0 / sampleRate).roundToLong().coerceAtLeast(baseMs + 1L)
        return words.mapNotNull { w ->
            if (w.fromUtf16 !in 0 until w.toUtf16 || w.toUtf16 > textLength) return@mapNotNull null
            val absStart = baseMs + w.startMs
            val absEnd = minOf(endMs, maxOf(absStart + 1L, baseMs + w.endMs))
            w.copy(startMs = absStart, endMs = absEnd)
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val DEFAULT_SILENCE_FINAL_MS = 700L
        const val DEFAULT_MAX_WINDOW_MS = 12_000L
        const val DEFAULT_OVERLAP_MS = 400L
        const val DEFAULT_DRAFT_INTERVAL_MS = 600L
        const val DEFAULT_MAX_QUEUED_CHUNKS = 32
        const val DEFAULT_SPEECH_RMS_THRESHOLD = 0.012f
        private const val FINISH_JOIN_TIMEOUT_MS = 30_000L
        private const val CANCEL_JOIN_TIMEOUT_MS = 2_000L

        internal fun appendPcm(dst: MutableList<Float>, src: ShortArray, count: Int) {
            for (i in 0 until count) {
                dst.add(src[i] / 32768f)
            }
        }

        internal fun computeRms(pcm: ShortArray, count: Int): Float {
            if (count <= 0) return 0f
            var sum = 0.0
            for (i in 0 until count) {
                val v = pcm[i] / 32768.0
                sum += v * v
            }
            return sqrt(sum / count).toFloat()
        }

        internal fun mergeIntervals(intervals: List<MissedInterval>): List<MissedInterval> {
            if (intervals.isEmpty()) return emptyList()
            val sorted = intervals.sortedBy { it.startSample }
            val merged = ArrayList<MissedInterval>(sorted.size)
            for (item in sorted) {
                val last = merged.lastOrNull()
                if (last != null && item.startSample <= last.endSample + SAMPLE_RATE / 2) {
                    merged[merged.lastIndex] = last.copy(endSample = maxOf(last.endSample, item.endSample))
                } else {
                    merged.add(item)
                }
            }
            return merged
        }

        /**
         * Прочитать только нужный участок `[startSample, endSample)` из PCM16 моно WAV,
         * не загружая весь файл целиком в память.
         */
        internal fun readWavSlice(wavFile: File, startSample: Long, endSample: Long): FloatArray? {
            if (endSample <= startSample) return null
            val headerSize = 44L
            if (wavFile.length() <= headerSize) return null
            return runCatching {
                RandomAccessFile(wavFile, "r").use { raf ->
                    val availableSamples = (raf.length() - headerSize) / 2L
                    val from = startSample.coerceIn(0L, availableSamples)
                    val to = endSample.coerceIn(from, availableSamples)
                    val count = (to - from).toInt()
                    if (count <= 0) return@use FloatArray(0)
                    raf.seek(headerSize + from * 2L)
                    val bytes = ByteArray(count * 2)
                    raf.readFully(bytes)
                    FloatArray(count) { i ->
                        val lo = bytes[i * 2].toInt() and 0xFF
                        val hi = bytes[i * 2 + 1].toInt()
                        val sample = (hi shl 8) or lo
                        sample / 32768f
                    }
                }
            }.getOrNull() ?: runCatching {
                val clip = WavDecoder().decode(wavFile.readBytes())
                val from = startSample.toInt().coerceIn(0, clip.samples.size)
                val to = endSample.toInt().coerceIn(from, clip.samples.size)
                clip.samples.copyOfRange(from, to)
            }.getOrNull()
        }
    }
}
