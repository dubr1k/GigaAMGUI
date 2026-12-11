package dev.dubr1k.gigaam.core.history

import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment

/** Одна запись журнала: что распознали, когда и с какими таймкодами. */
data class HistoryRecord(
    val id: String,
    val fileName: String,
    val createdAtMillis: Long,
    val durationSeconds: Double,
    val segments: List<TranscriptSegment>,
    /** Старые записи не содержат сведений о модели. */
    val modelLabel: String? = null,
) {
    fun toTranscript(): Transcript = Transcript(segments = segments, durationSeconds = durationSeconds)
}

/** Запись журнала из готовой расшифровки. */
fun Transcript.toHistoryRecord(
    id: String,
    fileName: String,
    createdAtMillis: Long,
    modelLabel: String,
): HistoryRecord = HistoryRecord(
    id = id,
    fileName = fileName,
    createdAtMillis = createdAtMillis,
    durationSeconds = durationSeconds,
    segments = segments,
    modelLabel = modelLabel,
)
