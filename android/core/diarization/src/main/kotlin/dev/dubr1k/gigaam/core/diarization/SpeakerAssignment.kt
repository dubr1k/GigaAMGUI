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

/** RNNT v4 не отдаёт время слов. Повторный ASR служит только для поиска границ. */
fun Transcript.alignSpeakers(
    turns: List<SpeakerTurn>,
    prefixes: ((TranscriptSegment, List<Double>) -> List<String>?)? = null,
    recognize: (SpeakerTurn) -> String,
): Transcript = copy(segments = segments.flatMap { segment ->
    val spans = speechSpans(segment, turns)
    val words = Regex("\\S+").findAll(segment.text).toList()
    if (spans.size < 2) return@flatMap listOf(segment.copy(speaker = SpeakerAssignment.speakerFor(
        turns, segment.startSeconds, segment.endSeconds,
    )?.let(SpeakerAssignment::defaultName) ?: segment.speaker))
    if (spans.size > 64 || words.size !in 2..512) return@flatMap listOf(segment)
    val parts = try {
        val boundaries = spans.zipWithNext { left, right ->
            ((left.endSeconds + right.startSeconds) / 2 - segment.startSeconds) /
                (segment.endSeconds - segment.startSeconds)
        }
        val texts = prefixes?.invoke(segment, boundaries)
        if (texts == null) alignWords(segment, words, spans, spans.map(recognize))
        else splitPrefixes(segment, words, spans, texts)
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (interrupted: InterruptedException) {
        throw interrupted
    } catch (_: Exception) {
        null
    }
    // Не приписываем смешанный фрагмент одному человеку при неопределённой границе.
    parts ?: listOf(segment)
})

// Вложенное срабатывание из соседнего окна не означает последовательную смену голоса.
private fun speechSpans(segment: TranscriptSegment, turns: List<SpeakerTurn>): List<SpeakerTurn> {
    val result = mutableListOf<SpeakerTurn>()
    for (turn in turns) {
        val start = maxOf(segment.startSeconds, turn.startSeconds)
        val end = minOf(segment.endSeconds, turn.endSeconds)
        if (end - start < 0.18) continue
        val previous = result.lastOrNull()
        if (previous != null && previous.speaker == turn.speaker) {
            result[result.lastIndex] = previous.copy(endSeconds = maxOf(end, previous.endSeconds))
            continue
        }
        if (previous != null && previous.endSeconds > start) {
            if (end - previous.endSeconds < 0.18) continue
            val boundary = (previous.endSeconds + start) / 2
            result[result.lastIndex] = previous.copy(endSeconds = boundary)
            result.add(turn.copy(startSeconds = boundary, endSeconds = end))
        } else result.add(turn.copy(startSeconds = start, endSeconds = end))
    }
    return result
}

// Минимальная редакционная дистанция. Строки матрицы — слова повторного ASR,
// столбцы — исходные слова. Сохраняем только границы реплик для обратного прохода.
private fun alignWords(
    segment: TranscriptSegment, words: List<MatchResult>, spans: List<SpeakerTurn>, probes: List<String>,
): List<TranscriptSegment>? {
    fun normalize(word: String) = word.lowercase().filter { it.isLetterOrDigit() }.replace('ё', 'е')
    val source = words.map { normalize(it.value) }
    val n = source.size
    var cost = IntArray(n + 1) { it }
    val back = mutableListOf<IntArray>()
    val references = probes.map { text -> text.split(Regex("\\s+")).map(::normalize).filter { it.isNotEmpty() } }
    if (references.any { it.isEmpty() } || references.sumOf { it.size } > 1024) return null
    for (probe in references) {
        var starts = IntArray(n + 1) { it }
        for (word in probe) {
            val next = IntArray(n + 1)
            val trace = IntArray(n + 1)
            next[0] = cost[0] + 1
            for (j in 1..n) {
                val match = cost[j - 1] + if (word == source[j - 1]) 0 else 1
                val skip = cost[j] + 1
                val extra = next[j - 1] + 1
                next[j] = minOf(match, skip, extra)
                trace[j] = when (next[j]) {
                    match -> starts[j - 1]
                    skip -> starts[j]
                    else -> trace[j - 1]
                }
            }
            starts = trace
            cost = next
        }
        back.add(starts)
    }
    if (cost[n] * 2 > maxOf(n, references.sumOf { it.size })) return null
    val output = mutableListOf<TranscriptSegment>()
    var end = n
    for (i in spans.indices.reversed()) {
        val start = back[i][end]
        if (start >= end) return null
        if (source.subList(start, end).none { it.isNotEmpty() && it in references[i] }) return null
        val span = spans[i]
        val text = segment.text.substring(words[start].range.first, words[end - 1].range.last + 1)
        output.add(TranscriptSegment(span.startSeconds, span.endSeconds, text, SpeakerAssignment.defaultName(span.speaker)))
        end = start
    }
    return output.asReversed().takeIf { end == 0 && it.size > 1 && it.joinToString(" ") { p -> p.text } == segment.text.trim() }
}

private fun splitPrefixes(
    segment: TranscriptSegment, words: List<MatchResult>, spans: List<SpeakerTurn>, texts: List<String>,
): List<TranscriptSegment>? {
    if (texts.size != spans.size || texts.last() != segment.text) return null
    val result = mutableListOf<TranscriptSegment>()
    var start = 0
    for ((index, prefix) in texts.withIndex()) {
        if (!segment.text.startsWith(prefix)) return null
        // Метка может проходить внутри слова: оставляем слово целиком с одной стороны.
        val end = words.count { (it.range.first + it.range.last) / 2 < prefix.length }
        if (end <= start) return null
        val span = spans[index]
        val text = segment.text.substring(words[start].range.first, words[end - 1].range.last + 1)
        result.add(TranscriptSegment(span.startSeconds, span.endSeconds, text, SpeakerAssignment.defaultName(span.speaker)))
        start = end
    }
    return result.takeIf { it.size > 1 && it.joinToString(" ") { p -> p.text } == segment.text.trim() }
}
