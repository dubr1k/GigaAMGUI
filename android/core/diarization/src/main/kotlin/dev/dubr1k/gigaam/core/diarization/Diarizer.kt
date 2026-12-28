package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource

enum class SpeakerStage { LOADING, SEGMENTATION, EMBEDDINGS, CLUSTERING, ASSIGNMENT }

data class SpeakerProgress(val stage: SpeakerStage, val completed: Int = 0, val total: Int = 0)

/** Отрезок речи одного спикера. */
data class SpeakerTurn(
    val startSeconds: Double,
    val endSeconds: Double,
    /** Номер спикера с нуля; подписи «Спикер 1» строятся на уровне интерфейса. */
    val speaker: Int,
)

/**
 * Диаризация целиком: сегментация pyannote → эмбеддинги WeSpeaker →
 * кластеризация → отрезки речи.
 *
 * Модели передаются путями: весов в репозитории нет. Без них диаризация
 * просто не включается, распознавание работает как обычно.
 */
class Diarizer(
    segmentationPath: String,
    embeddingPath: String,
    private val threshold: Float = SpeakerClusterer.DEFAULT_THRESHOLD,
    private val numSpeakers: Int? = null,
    intraOpThreads: Int = 2,
) : AutoCloseable {

    private val segmentation = SpeakerSegmentation(segmentationPath, intraOpThreads)
    private val embeddings = SpeakerEmbeddings(embeddingPath, intraOpThreads)

    /** Отрезки речи, отсортированные по времени; спикеры нумеруются с нуля. */
    fun diarize(
        samples: FloatArray,
        sampleRate: Int = 16_000,
        speakerCount: Int? = numSpeakers,
        progress: (SpeakerProgress) -> Unit = {},
    ): List<SpeakerTurn> = diarize(AudioClip(samples, sampleRate), speakerCount, progress)

    /** Одна кластеризация на весь файл, независимо от границ чтения PCM. */
    fun diarize(
        clip: PcmSource,
        speakerCount: Int? = numSpeakers,
        progress: (SpeakerProgress) -> Unit = {},
    ): List<SpeakerTurn> {
        if (clip.sampleCount == 0) return emptyList()

        val segmentationResult = segmentation.segment(clip) { done, total ->
            progress(SpeakerProgress(SpeakerStage.SEGMENTATION, done, total))
        }
        val embeddingResult = embeddings.extract(clip, segmentationResult) { done, total ->
            progress(SpeakerProgress(SpeakerStage.EMBEDDINGS, done, total))
        }
        val grouping = SpeakerProgress(SpeakerStage.CLUSTERING)
        progress(grouping)
        val labels = SpeakerClusterer(threshold, speakerCount).cluster(embeddingResult) { progress(grouping) }
        progress(SpeakerProgress(SpeakerStage.ASSIGNMENT))

        val turns = ArrayList<SpeakerTurn>()
        val frames = segmentationResult.frames
        val local = SpeakerSegmentation.LOCAL_SPEAKERS

        for (window in 0 until segmentationResult.windows) {
            val windowStart = segmentationResult.windowStarts[window]
            for (speaker in 0 until local) {
                val row = window * local + speaker
                val label = labels.getOrElse(row) { -1 }
                if (label < 0) continue

                var runStart = -1
                for (frame in 0..frames) {
                    val active = frame < frames &&
                        segmentationResult.probabilities[window][frame][speaker] >= SPEECH_THRESHOLD
                    if (active && runStart < 0) runStart = frame
                    if (!active && runStart >= 0) {
                        val start = windowStart + runStart * segmentationResult.frameStep
                        val end = minOf(windowStart + frame * segmentationResult.frameStep, clip.durationSeconds)
                        if (end - start >= MIN_TURN_SECONDS) {
                            turns.add(SpeakerTurn(start, end, label))
                        }
                        runStart = -1
                    }
                }
            }
        }

        return merge(turns)
    }

    /**
     * Склейка одинаковых спикеров через границу окна: перекрытие 5 секунд
     * даёт один и тот же отрезок дважды, а дробление на куски по 5 секунд
     * делает список нечитаемым.
     */
    private fun merge(turns: List<SpeakerTurn>): List<SpeakerTurn> {
        if (turns.isEmpty()) return emptyList()
        val sorted = turns.sortedWith(compareBy({ it.startSeconds }, { it.speaker }))
        val merged = ArrayList<SpeakerTurn>()
        for (turn in sorted) {
            val last = merged.lastOrNull()
            if (last != null && last.speaker == turn.speaker && turn.startSeconds - last.endSeconds <= MERGE_GAP_SECONDS) {
                merged[merged.lastIndex] = last.copy(endSeconds = maxOf(last.endSeconds, turn.endSeconds))
            } else {
                merged.add(turn)
            }
        }
        return merged
    }

    override fun close() {
        segmentation.close()
        embeddings.close()
    }

    companion object {
        const val SPEECH_THRESHOLD = 0.5f
        const val MIN_TURN_SECONDS = 0.25
        const val MERGE_GAP_SECONDS = 0.6
    }
}
