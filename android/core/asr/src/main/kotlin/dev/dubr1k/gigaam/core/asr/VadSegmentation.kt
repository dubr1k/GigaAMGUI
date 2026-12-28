package dev.dubr1k.gigaam.core.asr

/**
 * Интервал речи в сэмплах. Границы включительные и соответствуют логике
 * onnx-asr: `endSample` — позиция, на которой речь закончилась, и именно она
 * участвует в арифметике длительности.
 */
data class VadSegment(
    val startSample: Long,
    val endSample: Long,
) {
    val durationSamples: Long get() = endSample - startSample
}

/**
 * Сегментация речи по вероятностям VAD — точный перенос логики onnx-asr,
 * которой пользуется desktop-ядро:
 *
 * - кадр речи начинается при вероятности ≥ 0,5 и заканчивается ниже 0,35;
 * - короткие фрагменты (< 250 мс) отбрасываются, паузы (< 100 мс) не режут
 *   слово, длинные куски (> 20 с) разрезаются принудительно;
 * - к найденным границам добавляется 30 мс с обеих сторон.
 *
 * Всё считается в сэмплах, как в оригинале: округления там целочисленные,
 * и на секундах они дают расхождения в один кадр.
 */
object VadSegmentation {

    const val SAMPLE_RATE = 16_000
    const val HOP_SIZE = 512
    const val CONTEXT_SIZE = 64
    const val THRESHOLD = 0.5f
    const val NEGATIVE_THRESHOLD = 0.35f

    const val MIN_SPEECH_DURATION_MS = 250
    const val MAX_SPEECH_DURATION_SECONDS = 20
    const val MIN_SILENCE_DURATION_MS = 100
    const val SPEECH_PAD_MS = 30

    const val FRAME_DURATION_SECONDS = HOP_SIZE.toDouble() / SAMPLE_RATE

    /** Интервалы речи в сэмплах, без слияния соседних. */
    fun findSegments(probabilities: FloatArray, hopSize: Int = HOP_SIZE): List<VadSegment> {
        val segments = mutableListOf<VadSegment>()
        var inSpeech = false
        var start = 0L

        for (index in 0..probabilities.size) {
            // Хвостовая нулевая вероятность закрывает последний сегмент.
            val probability = if (index < probabilities.size) probabilities[index] else 0f
            if (!inSpeech && probability >= THRESHOLD) {
                inSpeech = true
                start = index.toLong() * hopSize
            } else if (inSpeech && probability < NEGATIVE_THRESHOLD) {
                inSpeech = false
                segments += VadSegment(start, index.toLong() * hopSize)
            }
        }
        return segments
    }

    /** Слияние сегментов по тем же правилам, что `BaseVad._merge_segments`. */
    fun mergeSegments(
        segments: List<VadSegment>,
        waveformLength: Long,
        sampleRate: Int = SAMPLE_RATE,
        minSpeechDurationMs: Int = MIN_SPEECH_DURATION_MS,
        maxSpeechDurationSeconds: Int = MAX_SPEECH_DURATION_SECONDS,
        minSilenceDurationMs: Int = MIN_SILENCE_DURATION_MS,
        speechPadMs: Int = SPEECH_PAD_MS,
    ): List<VadSegment> {
        val speechPad = speechPadMs.toLong() * sampleRate / 1000
        val minSpeechDuration = minSpeechDurationMs.toLong() * sampleRate / 1000 - 2 * speechPad
        val maxSpeechDuration = maxSpeechDurationSeconds.toLong() * sampleRate - 2 * speechPad
        val minSilenceDuration = minSilenceDurationMs.toLong() * sampleRate / 1000 + 2 * speechPad

        val infinity = Long.MAX_VALUE / 4
        var currentStart = -infinity
        var currentEnd = -infinity
        val result = mutableListOf<VadSegment>()

        val tail = segments + listOf(
            VadSegment(waveformLength, waveformLength),
            VadSegment(infinity, infinity),
        )
        for (segment in tail) {
            var start = segment.startSample
            // Последний кадр VAD дополнен нулями. Его конец нельзя считать
            // доступной речью при выборе разреза; служебный infinity не трогаем.
            val end = if (start < waveformLength) minOf(segment.endSample, waveformLength) else segment.endSample
            if (start - currentEnd < minSilenceDuration && end - currentStart < maxSpeechDuration) {
                currentEnd = end
                continue
            }
            if (currentStart < waveformLength && currentEnd > currentStart &&
                currentEnd - currentStart > minSpeechDuration
            ) {
                result += VadSegment(
                    maxOf(currentStart - speechPad, 0),
                    minOf(currentEnd + speechPad, waveformLength),
                )
            }
            while (end - start > maxSpeechDuration) {
                // Не оставляем в конце непрерывной речи обрывок, который затем
                // отфильтруется как короткий всплеск или исчезнет в перекрытии.
                val cut = start + maxSpeechDuration
                val split = if (end - cut <= minSpeechDuration + 2 * speechPad) {
                    start + (end - start) / 2
                } else cut
                result += VadSegment(maxOf(start - speechPad, 0), split + speechPad)
                start = split
            }
            currentStart = start
            currentEnd = end
        }
        return result
    }

    /** Полный путь: вероятности → интервалы в секундах, готовые для слияния регионов. */
    fun speechRegions(
        probabilities: FloatArray,
        waveformLength: Long,
        sampleRate: Int = SAMPLE_RATE,
        hopSize: Int = HOP_SIZE,
    ): List<SpeechRegion> {
        val merged = mergeSegments(
            findSegments(probabilities, hopSize),
            waveformLength = waveformLength,
            sampleRate = sampleRate,
        )
        return merged.map { segment ->
            SpeechRegion(
                startSeconds = segment.startSample.toDouble() / sampleRate,
                endSeconds = segment.endSample.toDouble() / sampleRate,
            )
        }
    }
}
