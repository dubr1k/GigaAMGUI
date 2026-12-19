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
    /** Версия формата файла журнала (1 — без слов, 2 — с необязательными words). */
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
) {
    fun toTranscript(): Transcript = Transcript(segments = segments, durationSeconds = durationSeconds)

    companion object {
        const val LEGACY_FORMAT_VERSION = 1
        const val CURRENT_FORMAT_VERSION = 2
    }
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
    formatVersion = HistoryRecord.CURRENT_FORMAT_VERSION,
)
