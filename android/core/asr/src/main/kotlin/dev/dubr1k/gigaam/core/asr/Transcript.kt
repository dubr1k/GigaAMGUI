package dev.dubr1k.gigaam.core.asr

/** Источник временных меток слова. */
enum class WordOrigin(val wireValue: String) {
    /** Метки получены непосредственно от движка распознавания. */
    ASR("asr"),

    /** Метки получены локальным выравниванием текста по аудио (например, CTC для v4). */
    ALIGNED("aligned"),
    ;

    companion object {
        fun fromWire(value: String?): WordOrigin =
            entries.firstOrNull { it.wireValue == value } ?: ASR
    }
}

/**
 * Слово внутри исходного фрагмента с полуоткрытыми границами времени
 * ``[startMs, endMs)`` и UTF-16 диапазоном ``[fromUtf16, toUtf16)`` относительно
 * ``TranscriptSegment.text`` (без имени спикера и таймкодов).
 */
data class TimedWord(
    val startMs: Long,
    val endMs: Long,
    val fromUtf16: Int,
    val toUtf16: Int,
    val origin: WordOrigin = WordOrigin.ASR,
)

/** Фрагмент расшифровки с таймкодами от начала файла. */
data class TranscriptSegment(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
    /** Имя говорящего, если диаризация сработала; иначе null. */
    val speaker: String? = null,
    /** Временные метки слов внутри ``text``; пустой список — режим «По фрагментам». */
    val words: List<TimedWord> = emptyList(),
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
            val mergedWords = ArrayList<TimedWord>(first.words.size)
            var allHaveWords = first.words.isNotEmpty()
            val firstTrimmed = first.text.trim()
            val firstLeadingOffset = first.text.indexOf(firstTrimmed).coerceAtLeast(0)
            if (allHaveWords) {
                for (w in first.words) {
                    val from = (w.fromUtf16 - firstLeadingOffset).coerceAtLeast(0)
                    val to = (w.toUtf16 - firstLeadingOffset).coerceAtMost(firstTrimmed.length)
                    if (to > from) mergedWords.add(w.copy(fromUtf16 = from, toUtf16 = to))
                }
            }
            val joined = buildString {
                append(firstTrimmed)
                while (index < segments.size && segments[index].speaker == speaker) {
                    val next = segments[index++]
                    if (next.text.isBlank()) continue
                    val nextTrimmed = next.text.trim()
                    val offsetInJoined = length + 1
                    append(' ').append(nextTrimmed)
                    end = maxOf(end, next.endSeconds)
                    if (allHaveWords && next.words.isNotEmpty()) {
                        val nextLead = next.text.indexOf(nextTrimmed).coerceAtLeast(0)
                        for (w in next.words) {
                            val from = offsetInJoined + (w.fromUtf16 - nextLead).coerceAtLeast(0)
                            val to = offsetInJoined + (w.toUtf16 - nextLead).coerceAtMost(nextTrimmed.length)
                            if (to > from) mergedWords.add(w.copy(fromUtf16 = from, toUtf16 = to))
                        }
                    } else {
                        allHaveWords = false
                    }
                }
            }
            add(
                first.copy(
                    endSeconds = end,
                    text = joined,
                    words = if (allHaveWords) mergedWords else emptyList(),
                ),
            )
        }
    }

    val isEmpty: Boolean get() = segments.all { it.text.isBlank() }
}
