package dev.dubr1k.gigaam.core.asr

/**
 * Речевой интервал на таймлайне файла. Значения — секунды от начала записи,
 * на выходе всегда отсортированы и не перекрываются.
 */
data class SpeechRegion(
    val startSeconds: Double,
    val endSeconds: Double,
) {
    val durationSeconds: Double get() = endSeconds - startSeconds
}

/**
 * Слияние интервалов речи перед нарезкой на окна энкодера.
 *
 * Перенос `merge_speech_regions` из desktop-ядра: те же пороги и то же
 * правило «не начинать новую область раньше конца предыдущей», иначе
 * перекрытие от паддинга VAD ломает монотонность таймлайна ASR.
 */
object SpeechRegionMerger {

    const val MAX_DURATION_SECONDS = 22.0
    const val MIN_DURATION_SECONDS = 15.0
    const val NEW_CHUNK_THRESHOLD_SECONDS = 0.2

    fun merge(
        regions: List<SpeechRegion>,
        audioDuration: Double,
        maxDuration: Double = MAX_DURATION_SECONDS,
        minDuration: Double = MIN_DURATION_SECONDS,
        newChunkThreshold: Double = NEW_CHUNK_THRESHOLD_SECONDS,
    ): List<SpeechRegion> {
        require(audioDuration >= 0.0) { "длительность не может быть отрицательной" }

        val valid = regions
            .map { region ->
                SpeechRegion(
                    startSeconds = region.startSeconds.coerceAtLeast(0.0),
                    endSeconds = region.endSeconds.coerceAtMost(audioDuration),
                )
            }
            .filter { it.endSeconds > it.startSeconds }
            .sortedBy { it.startSeconds }

        if (valid.isEmpty()) return emptyList()

        val boundaries = mutableListOf<SpeechRegion>()
        var currentStart = valid.first().startSeconds
        var currentEnd = valid.first().endSeconds

        for (region in valid.drop(1)) {
            if (region.endSeconds <= currentEnd) continue
            val currentDuration = currentEnd - currentStart
            val shouldFlush = currentDuration > newChunkThreshold &&
                (
                    currentDuration + (region.endSeconds - currentEnd) > maxDuration ||
                        currentDuration > minDuration
                    )
            if (shouldFlush) {
                boundaries += SpeechRegion(currentStart, currentEnd)
                // Речь из перекрытия уже отдана предыдущей областью.
                currentStart = maxOf(region.startSeconds, currentEnd)
            }
            currentEnd = region.endSeconds
        }

        if (currentEnd - currentStart > newChunkThreshold) {
            boundaries += SpeechRegion(currentStart, currentEnd)
        }
        return boundaries
    }
}
