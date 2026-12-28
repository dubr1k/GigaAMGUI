package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import dev.dubr1k.gigaam.core.media.PcmSource
import dev.dubr1k.gigaam.core.tinyasr.TinyAsrEngine
import dev.dubr1k.gigaam.core.tinyasr.TinyWord

/** JNI TinyASR принимает массив. Даём контекст по обе стороны стыка, но
 * на стыке используем одну оценку времени для обеих копий слова. */
internal fun transcribeTinyWindows(
    clip: PcmSource,
    listener: TranscriptionListener?,
    recognize: (FloatArray, (Float) -> Unit, (List<TinyWord>) -> Unit) -> List<TinyWord>,
): Transcript {
    val rate = clip.sampleRate
    val context = 2 * rate
    val segments = mutableListOf<TranscriptSegment>()
    var seam = mutableListOf<TinyWord>()
    var processed = 0.0
    var start = 0
    while (start < clip.sampleCount) {
        if (Thread.interrupted()) throw InterruptedException()
        val remaining = clip.sampleCount - start
        val end = if (remaining <= 60 * rate + context) clip.sampleCount else start + 60 * rate
        val from = maxOf(0, start - context)
        val to = end + minOf(context, clip.sampleCount - end)
        val base = from.toDouble() / rate
        val limit = end.toDouble() / rate
        val lower = start.toDouble() / rate
        val nextSeam = mutableListOf<TinyWord>()
        val words = mutableListOf<TinyWord>()
        var received = 0

        // words() передаёт накопленный список, а не только новую порцию.
        fun consume(collected: List<TinyWord>) {
            if (Thread.interrupted()) throw InterruptedException()
            val offset = words.size
            while (received < collected.size) {
                val word = collected[received++]
                val left = (base + word.startSeconds).coerceIn(0.0, clip.durationSeconds)
                val right = minOf(base + word.endSeconds, clip.durationSeconds)
                if (right <= left) continue
                val absolute = word.copy(startSeconds = left, endSeconds = right)
                if (left <= limit && right >= limit) nextSeam.add(absolute)
                // Два прохода могут сдвинуть середину через границу в любую
                // сторону. Сопоставляем одно вхождение, не удаляя повторы.
                val matched = seam.indexOfFirst {
                    it.text.equals(word.text, ignoreCase = true) && it.startSeconds < right && it.endSeconds > left
                }
                val reference = if (matched < 0) absolute else seam.removeAt(matched)
                val middle = (reference.startSeconds + reference.endSeconds) / 2
                if (middle >= lower && middle < limit) words.add(absolute)
            }
            if (listener != null && words.size > offset) {
                TinyAsrEngine.groupIntoReplies(words.subList(offset, words.size)).forEach(listener::onSegment)
            }
        }

        val collected = recognize(clip.read(from, to), { fraction ->
            if (Thread.interrupted()) throw InterruptedException()
            val seconds = base + fraction.toDouble() * (to - from) / rate
            processed = seconds.coerceIn(processed, limit)
            listener?.onProgress(processed)
        }, ::consume)
        consume(collected)
        segments.addAll(TinyAsrEngine.groupIntoReplies(words))
        seam = nextSeam
        processed = limit
        listener?.onProgress(limit)
        start = end
    }
    return Transcript(segments, clip.durationSeconds)
}
