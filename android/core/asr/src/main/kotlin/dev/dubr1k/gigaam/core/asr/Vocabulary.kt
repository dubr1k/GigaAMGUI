package dev.dubr1k.gigaam.core.asr

import kotlin.math.roundToLong

/**
 * Словарь модели: файл вида `токен индекс`, по строке на токен.
 *
 * Пробел в тексте кодируется символом `▁` (U+2581), blank-токен — последним
 * элементом словаря. Разбор намеренно строгий: индекс должен совпадать с
 * порядком строки, иначе текст поедет молча.
 */
class Vocabulary(
    val tokens: List<String>,
    val blankIndex: Int = tokens.lastIndex,
) {
    init {
        require(tokens.isNotEmpty()) { "словарь пуст" }
        require(blankIndex in tokens.indices) { "blank-токен вне словаря" }
    }

    val size: Int get() = tokens.size

    /** Текст из последовательности индексов без blank-токенов. */
    fun decode(indices: List<Int>): String {
        val withoutBlank = if (indices.any { it == blankIndex }) indices.filter { it != blankIndex } else indices
        return render(withoutBlank)
    }

    /**
     * Текст из готовых индексов: без фильтрации blank.
     *
     * Нужен RNN-T: там паддинг помечен −1 и уже отброшен, а последний индекс
     * словаря — обычный токен, а не blank (у v4 последний кусок это ``.—``).
     */
    fun render(indices: List<Int>): String = buildString {
        for (index in indices) {
            append(tokens.getOrElse(index) { "" })
        }
    }.replace(WORD_SEPARATOR, " ").trim()

    /**
     * Собрать локальные [TimedWord] из токенов и их кадров, не изменяя текст
     * [decode]/[render].
     *
     * Учитывает обычные пробелы (символьный CTC), разделитель SentencePiece
     * ``▁`` и знаки пунктуации. Поддерживает несколько токенов на одном кадре
     * (RNN-T) и явные конечные кадры серий (CTC).
     */
    fun buildTimedWords(
        tokenIds: IntArray,
        tokenStartFrames: IntArray,
        tokenEndFrames: IntArray? = null,
        frameDurationMs: Double = RecognitionResult.DEFAULT_FRAME_DURATION_MS,
        windowDurationMs: Long? = null,
        filterBlank: Boolean = false,
        emissionLagMs: Long = 0L,
    ): List<TimedWord> {
        if (tokenIds.isEmpty() || tokenStartFrames.size != tokenIds.size) return emptyList()
        if (tokenEndFrames != null && tokenEndFrames.size != tokenIds.size) return emptyList()
        if (!frameDurationMs.isFinite() || frameDurationMs <= 0.0) return emptyList()

        val renderedText = if (filterBlank) decode(tokenIds.toList()) else render(tokenIds.toList())
        if (renderedText.isBlank()) return emptyList()

        // Разворачиваем каждый токен в текст и фиксируем границы слов так, чтобы
        // сопоставление с renderedText всегда было точным по UTF-16.
        data class GroupedWord(
            val text: StringBuilder,
            var startMs: Long,
            var lastTokenStartMs: Long,
            var explicitEndMs: Long?,
        )

        val groups = ArrayList<GroupedWord>()
        var pendingWordBoundary = false
        var pendingSpBoundaryMs: Long? = null
        var prevStartMs = 0L

        for (i in tokenIds.indices) {
            val id = tokenIds[i]
            if (filterBlank && id == blankIndex) continue
            val rawPiece = tokens.getOrNull(id) ?: continue
            if (rawPiece.isEmpty()) continue

            val startFrame = tokenStartFrames[i]
            if (startFrame < 0) continue
            val rawStartMs = (startFrame * frameDurationMs).roundToLong().coerceAtLeast(prevStartMs)
            prevStartMs = rawStartMs

            val explicitEndMs = tokenEndFrames?.let { ends ->
                val ef = maxOf(startFrame, ends[i])
                ((ef + 1) * frameDurationMs).roundToLong()
            }

            // Токен может содержать несколько пробелов/▁ внутри себя (редко, но бывает).
            val hasSpSeparator = rawPiece.contains(WORD_SEPARATOR)
            val normalized = rawPiece.replace(WORD_SEPARATOR, " ")
            if (normalized.isBlank()) {
                pendingWordBoundary = true
                if (hasSpSeparator) pendingSpBoundaryMs = rawStartMs
                continue
            }
            var pos = 0
            while (pos < normalized.length) {
                if (normalized[pos].isWhitespace()) {
                    pendingWordBoundary = true
                    if (hasSpSeparator) pendingSpBoundaryMs = rawStartMs
                    pos++
                    continue
                }
                val chunkStart = pos
                while (pos < normalized.length && !normalized[pos].isWhitespace()) pos++
                val part = normalized.substring(chunkStart, pos)
                val startsNew = pendingWordBoundary
                val lagAdjusted = (rawStartMs - emissionLagMs.coerceAtLeast(0L)).coerceAtLeast(0L)
                val boundaryStartMs = if (
                    startsNew &&
                    pendingSpBoundaryMs != null &&
                    rawStartMs - pendingSpBoundaryMs!! in 0L..MAX_SP_BOUNDARY_GAP_MS
                ) {
                    pendingSpBoundaryMs!!
                } else if (groups.isNotEmpty()) {
                    maxOf(groups.last().startMs, lagAdjusted)
                } else {
                    lagAdjusted
                }
                pendingWordBoundary = false
                pendingSpBoundaryMs = null

                if (!startsNew && groups.isNotEmpty()) {
                    val g = groups[groups.lastIndex]
                    g.text.append(part)
                    g.lastTokenStartMs = maxOf(g.lastTokenStartMs, rawStartMs)
                    if (explicitEndMs != null) {
                        g.explicitEndMs = maxOf(g.explicitEndMs ?: explicitEndMs, explicitEndMs)
                    }
                } else if (isPunctuationOnly(part) && groups.isNotEmpty() && !startsNew) {
                    val g = groups[groups.lastIndex]
                    g.text.append(part)
                    g.lastTokenStartMs = maxOf(g.lastTokenStartMs, rawStartMs)
                    if (explicitEndMs != null) {
                        g.explicitEndMs = maxOf(g.explicitEndMs ?: explicitEndMs, explicitEndMs)
                    }
                } else {
                    groups.add(
                        GroupedWord(
                            text = StringBuilder(part),
                            startMs = boundaryStartMs,
                            lastTokenStartMs = rawStartMs,
                            explicitEndMs = explicitEndMs,
                        ),
                    )
                }
            }
        }

        if (groups.isEmpty()) return emptyList()

        val maxWindowMs = windowDurationMs?.coerceAtLeast(1L) ?: Long.MAX_VALUE
        val frameMsLong = frameDurationMs.roundToLong().coerceAtLeast(1L)
        val rawTimed = ArrayList<RawTimedWord>(groups.size)

        // Обработка нескольких слов, попавших на один кадр RNN-T: равномерно
        // раскладываем их внутри доступного слота, чтобы сохранить монотонность
        // и строгую ширину endMs > startMs.
        var gIdx = 0
        var prevEndMs = 0L
        while (gIdx < groups.size) {
            val g = groups[gIdx]
            if (tokenEndFrames == null) {
                // Группа слов с одинаковым startMs на одном кадре.
                var runEnd = gIdx + 1
                while (runEnd < groups.size && groups[runEnd].startMs == g.startMs) {
                    runEnd++
                }
                val count = runEnd - gIdx
                val baseStart = maxOf(prevEndMs, g.startMs).coerceAtMost((maxWindowMs - count).coerceAtLeast(0L))
                val nextStart = if (runEnd < groups.size) groups[runEnd].startMs else {
                    minOf(maxWindowMs, maxOf(baseStart + frameMsLong, g.lastTokenStartMs + frameMsLong))
                }
                // Для RNN-T не растягиваем конец слова через длинную паузу (> 450 мс после последнего токена).
                val slotEnd = if (runEnd < groups.size) {
                    val lastTok = groups[runEnd - 1].lastTokenStartMs
                    val capped = minOf(nextStart, lastTok + MAX_RNNT_WORD_TAIL_MS)
                    maxOf(baseStart + count.toLong(), minOf(maxWindowMs, capped))
                } else {
                    maxOf(baseStart + count.toLong(), minOf(maxWindowMs, nextStart))
                }
                val span = (slotEnd - baseStart).coerceAtLeast(count.toLong())
                for (k in 0 until count) {
                    val wStart = baseStart + (span * k) / count
                    val wEnd = maxOf(wStart + 1L, baseStart + (span * (k + 1)) / count)
                    rawTimed.add(
                        RawTimedWord(
                            text = groups[gIdx + k].text.toString(),
                            startMs = wStart,
                            endMs = minOf(maxWindowMs, wEnd).coerceAtLeast(wStart + 1L),
                            origin = WordOrigin.ASR,
                        ),
                    )
                    prevEndMs = rawTimed.last().endMs
                }
                gIdx = runEnd
            } else {
                val wStart = maxOf(prevEndMs, g.startMs)
                val rawEnd = g.explicitEndMs ?: (g.lastTokenStartMs + frameMsLong)
                val nextBound = if (gIdx + 1 < groups.size) groups[gIdx + 1].startMs else maxWindowMs
                val clampedEnd = minOf(rawEnd, maxWindowMs, maxOf(nextBound, wStart + 1L))
                val wEnd = maxOf(wStart + 1L, clampedEnd)
                rawTimed.add(
                    RawTimedWord(
                        text = g.text.toString(),
                        startMs = wStart,
                        endMs = wEnd,
                        origin = WordOrigin.ASR,
                    ),
                )
                prevEndMs = wEnd
                gIdx++
            }
        }

        val effectiveEndMs = maxOf(maxWindowMs.takeIf { it < Long.MAX_VALUE } ?: prevEndMs, prevEndMs)
        return PlaybackTimeline.matchWordSpans(
            text = renderedText,
            rawWords = rawTimed,
            segStartMs = 0L,
            segEndMs = effectiveEndMs,
        )
    }

    companion object {
        const val WORD_SEPARATOR = "▁"
        private const val MAX_RNNT_WORD_TAIL_MS = 450L
        private const val MAX_SP_BOUNDARY_GAP_MS = 400L

        private fun isPunctuationOnly(piece: String): Boolean =
            piece.isNotEmpty() && piece.all { ch ->
                ch.isWhitespace() || when (Character.getType(ch)) {
                    Character.CONNECTOR_PUNCTUATION.toInt(),
                    Character.DASH_PUNCTUATION.toInt(),
                    Character.START_PUNCTUATION.toInt(),
                    Character.END_PUNCTUATION.toInt(),
                    Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
                    Character.FINAL_QUOTE_PUNCTUATION.toInt(),
                    Character.OTHER_PUNCTUATION.toInt(),
                    Character.MATH_SYMBOL.toInt(),
                    Character.CURRENCY_SYMBOL.toInt(),
                    Character.MODIFIER_SYMBOL.toInt(),
                    Character.OTHER_SYMBOL.toInt(),
                    -> true

                    else -> false
                }
            }

        fun parse(content: String): Vocabulary {
            val tokens = content.lineSequence()
                .filter { it.isNotBlank() }
                .map { line ->
                    val separator = line.lastIndexOf(' ')
                    require(separator > 0) { "строка словаря без индекса: '$line'" }
                    line.substring(0, separator) to line.substring(separator + 1).toInt()
                }
                .toList()

            tokens.forEachIndexed { position, (_, index) ->
                require(index == position) {
                    "словарь нарушен: строка $position объявляет индекс $index"
                }
            }
            return Vocabulary(tokens.map { it.first })
        }
    }
}
