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

    /** Представление для чтения. Журнал и субтитры сохраняют исходные границы. */
    fun replies(): List<TranscriptSegment> = buildList {
        var index = 0
        while (index < segments.size) {
            val first = segments[index++]
            if (first.text.isBlank()) continue
            val speaker = first.speaker
            if (speaker.isNullOrBlank() || segments.getOrNull(index)?.speaker != speaker) {
                add(first)
                continue
            }
            var end = first.endSeconds
            val joined = buildString {
                append(first.text.trim())
                while (index < segments.size && segments[index].speaker == speaker) {
                    val next = segments[index++]
                    if (next.text.isBlank()) continue
                    append(' ').append(next.text.trim())
                    end = maxOf(end, next.endSeconds)
                }
            }
            add(first.copy(endSeconds = end, text = joined))
        }
    }

    val isEmpty: Boolean get() = segments.all { it.text.isBlank() }
}
