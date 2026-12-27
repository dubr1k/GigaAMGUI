package dev.dubr1k.gigaam.audio

import android.net.Uri
import dev.dubr1k.gigaam.core.asr.PlaybackTimeline
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.diarization.ReadingBlock
import kotlin.math.roundToLong

/** Полуоткрытый интервал в исходнике, независимо от скорости воспроизведения. */
internal data class TranscriptRange(val startMs: Long, val endMs: Long) {
    init { require(startMs >= 0 && endMs > startMs) }

    fun bounded(durationMs: Long): TranscriptRange? = when {
        durationMs <= 0L || endMs <= durationMs -> this
        startMs >= durationMs -> null
        else -> copy(endMs = durationMs)
    }
}

internal data class VideoClip(val source: Uri, val audioTrack: Int, val range: TranscriptRange)

/** Выделение может идти справа налево и охватывать несколько склеенных реплик. */
internal fun ReadingBlock.selectedRange(anchor: Int, focus: Int): TranscriptRange? {
    val left = minOf(anchor, focus).coerceAtLeast(0)
    val right = maxOf(anchor, focus).coerceAtMost(text.length)
    if (left >= right) return null
    var start = Long.MAX_VALUE
    var end = 0L
    for (part in parts) {
        val from = maxOf(left, part.textOffsetUtf16)
        val to = minOf(right, part.textOffsetUtf16 + part.textLengthUtf16)
        if (from >= to) continue
        val range = selectedRange(text, from, to, part.startSeconds, part.endSeconds, part.words) ?: continue
        start = minOf(start, range.startMs)
        end = maxOf(end, range.endMs)
    }
    return if (start < end) TranscriptRange(start, end) else null
}

internal fun selectedRange(
    text: String,
    from: Int,
    to: Int,
    startSeconds: Double,
    endSeconds: Double,
    words: List<TimedWord>,
): TranscriptRange? {
    if (!startSeconds.isFinite() || !endSeconds.isFinite() || from >= to) return null
    val left = from.coerceAtLeast(0)
    val right = to.coerceAtMost(text.length)
    if (left >= right) return null
    val start = (startSeconds * 1000).roundToLong().coerceAtLeast(0L)
    val end = (endSeconds * 1000).roundToLong()
    if (start >= end) return null
    // CTC и ручная правка могут оставить слова без времени в любой части реплики.
    // При таком пропуске нужна ВСЯ реплика; знаки препинания и пробелы не звучат.
    fun hasLetters(a: Int, b: Int) = (a until b).any { text[it].isLetterOrDigit() }
    var cursor = left
    var first: TimedWord? = null
    var last: TimedWord? = null
    for (word in PlaybackTimeline.validateWords(text, words, start, end)) {
        if (word.toUtf16 <= left) continue
        if (word.fromUtf16 >= right) break
        val wordStart = maxOf(left, word.fromUtf16)
        val wordEnd = minOf(right, word.toUtf16)
        if (hasLetters(cursor, wordStart)) return TranscriptRange(start, end)
        if (hasLetters(wordStart, wordEnd)) {
            if (first == null) first = word
            last = word
        }
        cursor = wordEnd
    }
    if (hasLetters(cursor, right)) return TranscriptRange(start, end)
    return if (first != null && last != null) TranscriptRange(first.startMs, last.endMs) else null
}
