package dev.dubr1k.gigaam.core.asr

import kotlin.math.roundToLong

enum class TargetLevel {
    WORD,
    SEGMENT,
}

data class PlaybackTarget(
    val startMs: Long,
    val level: TargetLevel,
    val segmentId: Int,
    val wordIndex: Int? = null,
)

data class ActivePosition(
    val segmentId: Int,
    val wordIndex: Int? = null,
)

data class PlaybackSegment(
    val id: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String? = null,
    val words: List<TimedWord> = emptyList(),
) {
    val hasWordTimestamps: Boolean get() = words.isNotEmpty()
}

/**
 * Общая временная шкала стенограммы для Android, согласованная по контракту
 * с ``src/core/playback_timeline.py`` и ``tests/fixtures/transcript_playback.json``.
 *
 * Интервалы времени полуоткрытые: ``[startMs, endMs)``.
 * При отсутствии или некорректности меток слов фрагмент переводится в режим
 * «По фрагментам». Подсветка не переносится через известную паузу.
 */
class PlaybackTimeline(
    val segments: List<PlaybackSegment>,
) {
    private val byId: Map<Int, PlaybackSegment> = segments.associateBy { it.id }
    private val sorted: List<PlaybackSegment> =
        segments.sortedWith(compareBy<PlaybackSegment>({ it.startMs }, { it.endMs }, { it.id }))
    private val maxEndPrefix: LongArray = LongArray(sorted.size).also { arr ->
        var running = -1L
        for (i in sorted.indices) {
            if (sorted[i].endMs > running) running = sorted[i].endMs
            arr[i] = running
        }
    }

    val hasWordTimestamps: Boolean get() = segments.any { it.hasWordTimestamps }

    fun target(segmentId: Int, wordIndex: Int? = null): PlaybackTarget? {
        val seg = byId[segmentId] ?: return null
        if (wordIndex != null && wordIndex in seg.words.indices) {
            return PlaybackTarget(
                startMs = seg.words[wordIndex].startMs,
                level = TargetLevel.WORD,
                segmentId = seg.id,
                wordIndex = wordIndex,
            )
        }
        return PlaybackTarget(
            startMs = seg.startMs,
            level = TargetLevel.SEGMENT,
            segmentId = seg.id,
            wordIndex = null,
        )
    }

    fun wordIndexAtUtf16(segmentId: Int, utf16Offset: Int): Int? {
        val seg = byId[segmentId] ?: return null
        if (seg.words.isEmpty() || utf16Offset < 0) return null
        var lo = 0
        var hi = seg.words.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val w = seg.words[mid]
            when {
                utf16Offset < w.fromUtf16 -> hi = mid - 1
                utf16Offset >= w.toUtf16 -> lo = mid + 1
                else -> return mid
            }
        }
        return null
    }

    fun targetAtUtf16(segmentId: Int, utf16Offset: Int): PlaybackTarget? {
        if (!byId.containsKey(segmentId)) return null
        return target(segmentId, wordIndexAtUtf16(segmentId, utf16Offset))
    }

    fun active(positionMs: Long): ActivePosition? {
        if (sorted.isEmpty() || positionMs < 0L) return null
        var idx = upperBoundSegmentStart(positionMs) - 1
        if (idx < 0) return null

        var fallbackSegment: PlaybackSegment? = null
        while (idx >= 0 && maxEndPrefix[idx] > positionMs) {
            val seg = sorted[idx]
            if (positionMs >= seg.startMs && positionMs < seg.endMs) {
                if (seg.words.isNotEmpty()) {
                    val wIdx = upperBoundWordStart(seg.words, positionMs) - 1
                    if (wIdx >= 0) {
                        val word = seg.words[wIdx]
                        if (positionMs >= word.startMs && positionMs < word.endMs) {
                            return ActivePosition(seg.id, wIdx)
                        }
                    }
                    // Пауза внутри размеченного фрагмента — подсветки нет.
                } else if (fallbackSegment == null) {
                    fallbackSegment = seg
                }
            }
            idx--
        }
        return fallbackSegment?.let { ActivePosition(it.id, null) }
    }

    private fun upperBoundSegmentStart(positionMs: Long): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].startMs <= positionMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun upperBoundWordStart(words: List<TimedWord>, positionMs: Long): Int {
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].startMs <= positionMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        private const val SEGMENT_ENVELOPE_TOLERANCE_MS = 50L

        fun fromTranscript(transcript: Transcript): PlaybackTimeline =
            fromSegments(transcript.segments)

        fun fromSegments(segments: List<TranscriptSegment>): PlaybackTimeline {
            val built = segments.mapIndexed { id, seg ->
                val startMs = secToMs(seg.startSeconds)
                val endMs = maxOf(startMs, secToMs(seg.endSeconds))
                val validated = validateWords(seg.text, seg.words, startMs, endMs)
                PlaybackSegment(
                    id = id,
                    startMs = startMs,
                    endMs = endMs,
                    text = seg.text,
                    speaker = seg.speaker?.takeIf { it.isNotEmpty() },
                    words = validated,
                )
            }
            return PlaybackTimeline(built)
        }

        fun validateWords(
            text: String,
            words: List<TimedWord>,
            segStartMs: Long,
            segEndMs: Long,
        ): List<TimedWord> {
            if (words.isEmpty()) return emptyList()
            var prevEndMs = -1L
            var prevToUtf16 = 0
            for (word in words) {
                if (word.startMs < 0L || word.endMs <= word.startMs) return emptyList()
                if (word.startMs < prevEndMs) return emptyList()
                if (word.startMs < segStartMs - SEGMENT_ENVELOPE_TOLERANCE_MS) return emptyList()
                if (segEndMs > segStartMs && word.endMs > segEndMs + SEGMENT_ENVELOPE_TOLERANCE_MS) {
                    return emptyList()
                }
                if (word.fromUtf16 < prevToUtf16 || word.toUtf16 <= word.fromUtf16 || word.toUtf16 > text.length) {
                    return emptyList()
                }
                prevEndMs = word.endMs
                prevToUtf16 = word.toUtf16
            }
            return words
        }

        /** Сопоставить список слов с исходным текстом фрагмента в UTF-16 (не изменяя текст). */
        fun matchWordSpans(
            text: String,
            rawWords: List<RawTimedWord>,
            segStartMs: Long,
            segEndMs: Long,
        ): List<TimedWord> {
            if (rawWords.isEmpty()) return emptyList()
            val result = ArrayList<TimedWord>(rawWords.size)
            var cursor = 0
            var prevEndMs = -1L
            for (item in rawWords) {
                val trimmed = item.text.trim()
                if (trimmed.isEmpty()) return emptyList()
                if (item.startMs < 0L || item.endMs <= item.startMs) return emptyList()
                if (item.startMs < prevEndMs) return emptyList()
                if (item.startMs < segStartMs - SEGMENT_ENVELOPE_TOLERANCE_MS) return emptyList()
                if (segEndMs > segStartMs && item.endMs > segEndMs + SEGMENT_ENVELOPE_TOLERANCE_MS) {
                    return emptyList()
                }
                val span = findWordSpan(text, trimmed, cursor) ?: return emptyList()
                result.add(
                    TimedWord(
                        startMs = item.startMs,
                        endMs = item.endMs,
                        fromUtf16 = span.first,
                        toUtf16 = span.second,
                        origin = item.origin,
                    ),
                )
                prevEndMs = item.endMs
                cursor = span.second
            }
            return result
        }

        internal fun findWordSpan(text: String, needle: String, cursor: Int): Pair<Int, Int>? {
            if (needle.isEmpty() || cursor > text.length) return null
            val exact = text.indexOf(needle, cursor)
            if (exact >= 0) return exact to (exact + needle.length)

            val lowerText = text.lowercase()
            val lowerNeedle = needle.lowercase()
            val ci = lowerText.indexOf(lowerNeedle, cursor)
            if (ci >= 0) return ci to (ci + needle.length)

            val core = stripEdgePunct(lowerNeedle)
            if (core.isEmpty()) return null
            val corePos = lowerText.indexOf(core, cursor)
            if (corePos >= 0) return corePos to (corePos + core.length)
            return null
        }

        private fun stripEdgePunct(token: String): String {
            var start = 0
            var end = token.length
            while (start < end && isEdgePunct(token[start])) start++
            while (end > start && isEdgePunct(token[end - 1])) end--
            return token.substring(start, end)
        }

        private fun isEdgePunct(ch: Char): Boolean {
            if (ch.isWhitespace()) return true
            val type = Character.getType(ch)
            return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
                type == Character.DASH_PUNCTUATION.toInt() ||
                type == Character.START_PUNCTUATION.toInt() ||
                type == Character.END_PUNCTUATION.toInt() ||
                type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                type == Character.OTHER_PUNCTUATION.toInt() ||
                type == Character.MATH_SYMBOL.toInt() ||
                type == Character.CURRENCY_SYMBOL.toInt() ||
                type == Character.MODIFIER_SYMBOL.toInt() ||
                type == Character.OTHER_SYMBOL.toInt()
        }

        private fun secToMs(seconds: Double): Long {
            if (!seconds.isFinite() || seconds <= 0.0) return 0L
            return (seconds * 1000.0).roundToLong()
        }
    }
}

data class RawTimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val origin: WordOrigin = WordOrigin.ASR,
)
