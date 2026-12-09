package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment

/**
 * Назначение спикера реплике распознавания.
 *
 * Порядок как в настольной версии: сначала максимальное перекрытие по
 * времени, потом точка середины реплики, потом ближайший отрезок. Простое
 * «первое пересечение» ошибается на коротких вставках и на стыках, где
 * диаризация и распознавание режут речь по-разному.
 */
object SpeakerAssignment {

    fun speakerFor(turns: List<SpeakerTurn>, startSeconds: Double, endSeconds: Double): Int? {
        if (turns.isEmpty()) return null

        var bestSpeaker: Int? = null
        var bestOverlap = 0.0
        for (turn in turns) {
            val overlap = minOf(endSeconds, turn.endSeconds) - maxOf(startSeconds, turn.startSeconds)
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                bestSpeaker = turn.speaker
            }
        }
        if (bestSpeaker != null) return bestSpeaker

        val middle = (startSeconds + endSeconds) / 2
        turns.firstOrNull { middle >= it.startSeconds && middle <= it.endSeconds }?.let { return it.speaker }

        return turns.minByOrNull {
            val distance = when {
                middle < it.startSeconds -> it.startSeconds - middle
                middle > it.endSeconds -> middle - it.endSeconds
                else -> 0.0
            }
            distance
        }?.speaker
    }

    /** Подпись спикера по умолчанию: «Спикер 1», «Спикер 2» — как в настольной версии. */
    fun defaultName(speaker: Int): String = "Спикер ${speaker + 1}"
}

/** Копия расшифровки, где у каждой реплики проставлен спикер. */
fun Transcript.withSpeakers(
    turns: List<SpeakerTurn>,
    names: (Int) -> String = SpeakerAssignment::defaultName,
): Transcript = Transcript(
    segments = segments.map { segment ->
        val speaker = SpeakerAssignment.speakerFor(turns, segment.startSeconds, segment.endSeconds)
        TranscriptSegment(
            startSeconds = segment.startSeconds,
            endSeconds = segment.endSeconds,
            text = segment.text,
            speaker = speaker?.let(names) ?: segment.speaker,
        )
    },
    durationSeconds = durationSeconds,
)
