package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.features.LogMelFeatures
import dev.dubr1k.gigaam.core.media.AudioClip
import kotlin.math.roundToLong

/**
 * Полный путь «аудио → текст» без Android-зависимостей: VAD находит речь,
 * каждое окно уходит в распознаватель, результаты склеиваются с таймкодами
 * исходного файла.
 *
 * Без VAD (или если он не нашёл речи) файл режется на окна фиксированной
 * длины: так ведёт себя desktop-ядро, и это лучше, чем отдать пустой ответ на
 * запись, где VAD ошибся.
 *
 * Локальные метки слов (0..длительность окна) переводятся в абсолютные
 * миллисекунды ровно один раз по фактическому началу окна. При отсутствии
 * меток слов от распознавателя (например, v4 RNN-T ONNX) может использоваться
 * опциональный [aligner] без замены исходного текста.
 */
class TranscriptionPipeline(
    private val recognizer: Recognizer,
    private val features: LogMelFeatures = LogMelFeatures(),
    private val vad: VadDetector? = null,
    private val sampleRate: Int = VadSegmentation.SAMPLE_RATE,
    private val fallbackWindowSeconds: Double = 20.0,
    private val aligner: CtcWordAligner? = null,
) {

    /**
     * [listener] получает прогресс и каждую готовую реплику — по ним экран
     * показывает текст по мере распознавания.
     */
    fun transcribe(clip: AudioClip, listener: TranscriptionListener? = null): Transcript {
        val duration = clip.samples.size.toDouble() / clip.sampleRate
        if (clip.samples.isEmpty()) return Transcript(emptyList(), 0.0)

        val regions = speechRegions(clip)
        val segments = regions.mapNotNull { region ->
            val window = slice(clip, region)
            if (window.isEmpty()) return@mapNotNull null
            val windowFeatures = features.extract(window)
            if (windowFeatures.isEmpty()) return@mapNotNull null
            val result = recognizer.recognize(windowFeatures)
            if (result.text.isBlank()) return@mapNotNull null

            val regionStartMs = (region.startSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
            val regionEndMs = (region.endSeconds * 1000.0).roundToLong().coerceAtLeast(regionStartMs)
            val windowDurationMs = (regionEndMs - regionStartMs).coerceAtLeast(1L)

            val absoluteWords = when {
                result.words.isNotEmpty() -> shiftWordsToAbsolute(
                    words = result.words,
                    regionStartMs = regionStartMs,
                    regionEndMs = regionEndMs,
                    textLength = result.text.length,
                )

                aligner != null -> aligner.align(
                    text = result.text,
                    features = windowFeatures,
                    windowStartMs = regionStartMs,
                    windowDurationMs = windowDurationMs,
                )

                else -> emptyList()
            }

            val segment = TranscriptSegment(
                startSeconds = region.startSeconds,
                endSeconds = region.endSeconds,
                text = result.text,
                words = absoluteWords,
            )
            listener?.onSegment(segment)
            listener?.onProgress(region.endSeconds)
            segment
        }

        return Transcript(segments, duration)
    }

    fun prefixTexts(clip: AudioClip, segment: TranscriptSegment, fractions: List<Double>): List<String>? {
        val rnnt = recognizer as? GigaAmRnntRecognizer ?: return null
        val window = slice(clip, SpeechRegion(segment.startSeconds, segment.endSeconds))
        if (window.isEmpty()) return null
        return rnnt.prefixTexts(features.extract(window), fractions)
    }

    private fun speechRegions(clip: AudioClip): List<SpeechRegion> {
        val source = vad ?: return fixedWindows(clip)
        val probabilities = source.speechProbabilities(clip.samples, clip.sampleRate)
        if (probabilities.isEmpty()) return fixedWindows(clip)

        val regions = SpeechRegionMerger.merge(
            VadSegmentation.speechRegions(probabilities, waveformLength = clip.samples.size.toLong()),
            audioDuration = clip.samples.size.toDouble() / sampleRate,
        )
        return regions.ifEmpty { fixedWindows(clip) }
    }

    private fun fixedWindows(clip: AudioClip): List<SpeechRegion> {
        val duration = clip.samples.size.toDouble() / clip.sampleRate
        if (duration <= fallbackWindowSeconds) return listOf(SpeechRegion(0.0, duration))

        val windows = ArrayList<SpeechRegion>()
        var start = 0.0
        while (start < duration) {
            val end = minOf(start + fallbackWindowSeconds, duration)
            if (end - start > 0.2) windows += SpeechRegion(start, end)
            start = end
        }
        return windows
    }

    /** Сэмплы региона; если частота не та, что ждёт модель, окно приводится грубо — ресемплер живёт в `core/media`. */
    private fun slice(clip: AudioClip, region: SpeechRegion): FloatArray {
        val from = (region.startSeconds * clip.sampleRate).toInt().coerceIn(0, clip.samples.size)
        val to = (region.endSeconds * clip.sampleRate).toInt().coerceIn(from, clip.samples.size)
        return clip.samples.copyOfRange(from, to)
    }

    companion object {
        /** Перевод локальной отметки окна в абсолютную (мс). */
        fun absoluteMs(windowStartMs: Long, localMs: Long): Long = windowStartMs + localMs

        /** Перевести локальные метки слов окна в абсолютные и проверить инварианты. */
        fun shiftWordsToAbsolute(
            words: List<TimedWord>,
            regionStartMs: Long,
            regionEndMs: Long,
            textLength: Int,
        ): List<TimedWord> {
            if (words.isEmpty()) return emptyList()
            val shifted = ArrayList<TimedWord>(words.size)
            var prevEnd = regionStartMs
            for (word in words) {
                if (word.fromUtf16 < 0 || word.toUtf16 <= word.fromUtf16 || word.toUtf16 > textLength) {
                    return emptyList()
                }
                val start = maxOf(prevEnd, absoluteMs(regionStartMs, word.startMs))
                val rawEnd = absoluteMs(regionStartMs, word.endMs)
                val end = minOf(maxOf(regionEndMs, start + 1L), maxOf(start + 1L, rawEnd))
                if (end <= start) return emptyList()
                shifted.add(word.copy(startMs = start, endMs = end))
                prevEnd = end
            }
            return shifted
        }
    }
}
