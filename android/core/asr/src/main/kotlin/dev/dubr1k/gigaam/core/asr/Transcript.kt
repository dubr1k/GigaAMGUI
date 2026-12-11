package dev.dubr1k.gigaam.core.asr

/** Фрагмент расшифровки с таймкодами от начала файла. */
data class TranscriptSegment(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
    /** Имя говорящего, если диаризация сработала; иначе null. */
    val speaker: String? = null,
)

/** Готовая расшифровка файла. */
data class Transcript(
    val segments: List<TranscriptSegment>,
    val durationSeconds: Double,
) {
    /** Сплошной текст: сегменты через пробел, пустые пропущены. */
    val text: String get() = segments
        .map { it.text.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    val isEmpty: Boolean get() = segments.all { it.text.isBlank() }
}
