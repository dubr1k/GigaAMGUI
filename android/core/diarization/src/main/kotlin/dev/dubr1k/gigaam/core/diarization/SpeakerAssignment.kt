package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.asr.PlaybackTarget
import dev.dubr1k.gigaam.core.asr.TargetLevel
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import kotlin.math.roundToLong

/**
 * Одна исходная часть внутри объединённого блока чтения [ReadingBlock].
 *
 * Хранит индекс исходного фрагмента в [Transcript.segments] и смещение в
 * общем тексте блока, чтобы нажатие во второй половине объединённой реплики
 * вело ровно во второй исходный фрагмент (или слово внутри него).
 */
data class ReadingBlockPart(
    val segmentIndex: Int,
    val startSeconds: Double,
    val endSeconds: Double,
    val textOffsetUtf16: Int,
    val textLengthUtf16: Int,
    /** Слова исходного фрагмента со смещениями ``fromUtf16..toUtf16`` в координатах [ReadingBlock.text]. */
    val words: List<TimedWord>,
)

/**
 * Блок чтения для экрана стенограммы: соседние фрагменты одного спикера
 * объединяются визуально, но каждый фрагмент сохраняет свою ссылку и метки.
 * Экспорт субтитров SRT/VTT продолжает использовать исходные [Transcript.segments]
 * и [Transcript.replies] без изменений.
 */
data class ReadingBlock(
    val speaker: String?,
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
    val parts: List<ReadingBlockPart>,
) {
    /** Все слова блока в координатах [text] с привязкой к исходному фрагменту. */
    val hasWordTimestamps: Boolean get() = parts.any { it.words.isNotEmpty() }

    /**
     * Разрешить нажатие в UTF-16 позиции [offsetUtf16] внутри [text].
     *
     * Если клик пришёлся на слово с метками — возвращает его [PlaybackTarget]
     * уровня [TargetLevel.WORD]. Иначе — начало исходного фрагмента, которому
     * принадлежит эта часть объединённой реплики ([TargetLevel.SEGMENT]).
     */
    fun targetAtUtf16(offsetUtf16: Int): PlaybackTarget? {
        if (parts.isEmpty()) return null
        val clamped = offsetUtf16.coerceIn(0, (text.length - 1).coerceAtLeast(0))
        val part = parts.firstOrNull { clamped in it.textOffsetUtf16 until (it.textOffsetUtf16 + it.textLengthUtf16) }
            ?: parts.lastOrNull { clamped >= it.textOffsetUtf16 }
            ?: parts.first()

        val wordIdx = part.words.indexOfFirst { clamped in it.fromUtf16 until it.toUtf16 }
        if (wordIdx >= 0) {
            return PlaybackTarget(
                startMs = part.words[wordIdx].startMs,
                level = TargetLevel.WORD,
                segmentId = part.segmentIndex,
                wordIndex = wordIdx,
            )
        }
        return PlaybackTarget(
            startMs = (part.startSeconds * 1000.0).roundToLong().coerceAtLeast(0L),
            level = TargetLevel.SEGMENT,
            segmentId = part.segmentIndex,
            wordIndex = null,
        )
    }
}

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

    /**
     * Собрать блоки чтения со ссылками на исходные индексы фрагментов и
     * смещениями текста. Соответствует группировке `Transcript.replies()`.
     */
    fun readingBlocks(segments: List<TranscriptSegment>): List<ReadingBlock> = buildList {
        var index = 0
        while (index < segments.size) {
            val firstIdx = index++
            val first = segments[firstIdx]
            if (first.text.isBlank()) continue
            val speaker = first.speaker
            val blockText = StringBuilder()
            val parts = ArrayList<ReadingBlockPart>()

            fun appendSegment(segIdx: Int, seg: TranscriptSegment) {
                val trimmed = seg.text.trim()
                if (trimmed.isEmpty()) return
                val leadTrim = seg.text.indexOf(trimmed).coerceAtLeast(0)
                if (blockText.isNotEmpty()) blockText.append(' ')
                val blockOffset = blockText.length
                blockText.append(trimmed)
                val shiftedWords = seg.words.mapNotNull { w ->
                    val relFrom = (w.fromUtf16 - leadTrim).coerceAtLeast(0)
                    val relTo = (w.toUtf16 - leadTrim).coerceAtMost(trimmed.length)
                    if (relTo <= relFrom) null
                    else w.copy(fromUtf16 = blockOffset + relFrom, toUtf16 = blockOffset + relTo)
                }
                parts.add(
                    ReadingBlockPart(
                        segmentIndex = segIdx,
                        startSeconds = seg.startSeconds,
                        endSeconds = seg.endSeconds,
                        textOffsetUtf16 = blockOffset,
                        textLengthUtf16 = trimmed.length,
                        words = shiftedWords,
                    ),
                )
            }

            appendSegment(firstIdx, first)
            var end = first.endSeconds
            if (!speaker.isNullOrBlank()) {
                while (index < segments.size && segments[index].speaker == speaker) {
                    val nextIdx = index++
                    val next = segments[nextIdx]
                    if (next.text.isBlank()) continue
                    appendSegment(nextIdx, next)
                    end = maxOf(end, next.endSeconds)
                }
            }
            add(
                ReadingBlock(
                    speaker = speaker,
                    startSeconds = first.startSeconds,
                    endSeconds = end,
                    text = blockText.toString(),
                    parts = parts,
                ),
            )
        }
    }
}

/** Копия расшифровки, где у каждой реплики проставлен спикер и сохранены метки слов. */
fun Transcript.withSpeakers(
    turns: List<SpeakerTurn>,
    names: (Int) -> String = SpeakerAssignment::defaultName,
): Transcript = Transcript(
    segments = segments.map { segment ->
        val speaker = SpeakerAssignment.speakerFor(turns, segment.startSeconds, segment.endSeconds)
        segment.copy(speaker = speaker?.let(names) ?: segment.speaker)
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
    if (spans.size < 2) {
        return@flatMap listOf(
            segment.copy(
                speaker = SpeakerAssignment.speakerFor(
                    turns,
                    segment.startSeconds,
                    segment.endSeconds,
                )?.let(SpeakerAssignment::defaultName) ?: segment.speaker,
            ),
        )
    }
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

/** Перенести слова исходного фрагмента, попавшие в подстроку `[subStart, subEndExclusive)`. */
private fun sliceSegmentWords(
    sourceWords: List<TimedWord>,
    subStart: Int,
    subEndExclusive: Int,
): List<TimedWord> {
    if (sourceWords.isEmpty()) return emptyList()
    val subLen = subEndExclusive - subStart
    if (subLen <= 0) return emptyList()
    return sourceWords.mapNotNull { w ->
        if (w.fromUtf16 >= subStart && w.toUtf16 <= subEndExclusive) {
            w.copy(fromUtf16 = w.fromUtf16 - subStart, toUtf16 = w.toUtf16 - subStart)
        } else {
            null
        }
    }
}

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
    segment: TranscriptSegment,
    words: List<MatchResult>,
    spans: List<SpeakerTurn>,
    probes: List<String>,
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
        val subStart = words[start].range.first
        val subEndExclusive = words[end - 1].range.last + 1
        val text = segment.text.substring(subStart, subEndExclusive)
        val partWords = sliceSegmentWords(segment.words, subStart, subEndExclusive)
        output.add(
            TranscriptSegment(
                startSeconds = span.startSeconds,
                endSeconds = span.endSeconds,
                text = text,
                speaker = SpeakerAssignment.defaultName(span.speaker),
                words = partWords,
            ),
        )
        end = start
    }
    return output.asReversed().takeIf { end == 0 && it.size > 1 && it.joinToString(" ") { p -> p.text } == segment.text.trim() }
}

private fun splitPrefixes(
    segment: TranscriptSegment,
    words: List<MatchResult>,
    spans: List<SpeakerTurn>,
    texts: List<String>,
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
        val subStart = words[start].range.first
        val subEndExclusive = words[end - 1].range.last + 1
        val text = segment.text.substring(subStart, subEndExclusive)
        val partWords = sliceSegmentWords(segment.words, subStart, subEndExclusive)
        result.add(
            TranscriptSegment(
                startSeconds = span.startSeconds,
                endSeconds = span.endSeconds,
                text = text,
                speaker = SpeakerAssignment.defaultName(span.speaker),
                words = partWords,
            ),
        )
        start = end
    }
    return result.takeIf { it.size > 1 && it.joinToString(" ") { p -> p.text } == segment.text.trim() }
}
