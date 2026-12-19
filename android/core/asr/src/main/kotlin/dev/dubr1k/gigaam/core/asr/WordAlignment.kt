package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * Локальное CTC-выравнивание текста по аудио (Viterbi forced alignment) для
 * моделей без временных меток кадров (в первую очередь GigaAM v4 RNN-T ONNX).
 *
 * Не изменяет исходный текст, пунктуацию, регистр и спикеров; возвращает
 * ``TimedWord`` с ``origin = WordOrigin.ALIGNED`` только для уверенно
 * сопоставленных слов.
 */
object WordAlignment {

    private const val NEG_INF = -1e30
    const val DEFAULT_FRAME_DURATION_MS = 40.0
    const val DEFAULT_MIN_MEAN_LOG_PROB = -4.5
    const val DEFAULT_MAX_LOG_PROB_DEFICIT = 3.5

    /**
     * Выровнять слова [text] по матрице [logProbs] (``frames × vocabSize``).
     *
     * Диапазоны ``fromUtf16..toUtf16`` относятся к исходному [text].
     */
    fun alignLogProbs(
        text: String,
        logProbs: Array<FloatArray>,
        vocabulary: Vocabulary,
        frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
        windowStartMs: Long = 0L,
        windowDurationMs: Long? = null,
        minMeanLogProb: Double = DEFAULT_MIN_MEAN_LOG_PROB,
        maxLogProbDeficit: Double = DEFAULT_MAX_LOG_PROB_DEFICIT,
    ): List<TimedWord> {
        if (text.isBlank() || logProbs.isEmpty()) return emptyList()
        val numFrames = logProbs.size
        val vocabSize = vocabulary.size
        if (logProbs[0].size < vocabSize) return emptyList()
        val blankId = vocabulary.blankIndex
        require(frameDurationMs > 0.0 && frameDurationMs.isFinite()) {
            "длительность кадра должна быть положительной"
        }

        val wordSpans = extractWordSpans(text)
        if (wordSpans.isEmpty()) return emptyList()

        val tokenToId = HashMap<String, Int>(vocabSize)
        var isBpe = false
        var hasUpper = false
        var hasYo = false
        var maxPieceLen = 1
        for (i in 0 until vocabSize) {
            if (i == blankId) continue
            val piece = vocabulary.tokens[i]
            tokenToId[piece] = i
            if (piece.startsWith(Vocabulary.WORD_SEPARATOR)) isBpe = true
            if (piece.any { it.isUpperCase() }) hasUpper = true
            if ('ё' in piece || 'Ё' in piece) hasYo = true
            if (piece.length > maxPieceLen) maxPieceLen = piece.length
        }

        val states = ArrayList<Int>()
        states.add(blankId)
        val wordRanges = ArrayList<WordStateRange?>(wordSpans.size)
        var alignableWords = 0

        for (span in wordSpans) {
            val cleaned = cleanWord(span.word, allowCase = hasUpper, hasYo = hasYo)
            val tokIds = tokenizeWord(cleaned, tokenToId, isBpe, maxPieceLen)
            if (tokIds.isEmpty()) {
                // Wildcard для непредставимого в словаре слова (например, цифры).
                states.add(-1)
                states.add(blankId)
                wordRanges.add(null)
                continue
            }
            alignableWords++
            val firstState = states.size
            for (tid in tokIds) {
                states.add(tid)
                states.add(blankId)
            }
            val lastState = states.size - 2
            wordRanges.add(WordStateRange(firstState, lastState, span.fromUtf16, span.toUtf16))
        }

        if (alignableWords == 0) return emptyList()

        val numStates = states.size
        var minFramesNeeded = 0
        var prevTok: Int? = null
        var sCheck = 1
        while (sCheck < numStates) {
            val tok = states[sCheck]
            if (tok != -1) {
                minFramesNeeded += if (prevTok != null && tok == prevTok) 2 else 1
                prevTok = tok
            }
            sCheck += 2
        }
        if (numFrames < maxOf(1, minFramesNeeded)) return emptyList()

        val frameBest = FloatArray(numFrames)
        for (t in 0 until numFrames) {
            val row = logProbs[t]
            var best = row[0]
            for (v in 1 until vocabSize) {
                if (row[v] > best) best = row[v]
            }
            frameBest[t] = best
        }

        val canSkip = BooleanArray(numStates)
        for (s in 2 until numStates) {
            if (s % 2 == 1) {
                if (states[s] == -1 || states[s - 2] == -1 || states[s] != states[s - 2]) {
                    canSkip[s] = true
                }
            } else if (states[s - 1] == -1) {
                canSkip[s] = true
            }
        }

        var prevDp = DoubleArray(numStates) { NEG_INF }
        var currDp = DoubleArray(numStates) { NEG_INF }
        val backptr = Array(numFrames) { ByteArray(numStates) }

        fun emit(t: Int, s: Int): Double {
            val tok = states[s]
            return if (tok >= 0) logProbs[t][tok].toDouble() else frameBest[t].toDouble() - 1.5
        }

        prevDp[0] = emit(0, 0)
        if (numStates > 1) prevDp[1] = emit(0, 1)

        for (t in 1 until numFrames) {
            val bpRow = backptr[t]
            for (s in 0 until numStates) {
                var best = prevDp[s]
                var choice: Byte = 0
                if (s >= 1 && prevDp[s - 1] > best) {
                    best = prevDp[s - 1]
                    choice = 1
                }
                if (canSkip[s] && prevDp[s - 2] > best) {
                    best = prevDp[s - 2]
                    choice = 2
                }
                currDp[s] = if (best <= NEG_INF / 2) NEG_INF else best + emit(t, s)
                bpRow[s] = choice
            }
            val tmp = prevDp
            prevDp = currDp
            currDp = tmp
        }

        var currState = if (prevDp[numStates - 1] >= prevDp[numStates - 2]) {
            numStates - 1
        } else {
            numStates - 2
        }
        if (prevDp[currState] <= NEG_INF / 2) return emptyList()

        val path = IntArray(numFrames)
        for (t in numFrames - 1 downTo 0) {
            path[t] = currState
            currState -= backptr[t][currState].toInt()
        }

        val stateFirst = IntArray(numStates) { -1 }
        val stateLast = IntArray(numStates) { -1 }
        val stateScoreSum = DoubleArray(numStates)
        val stateDeficitSum = DoubleArray(numStates)
        val stateCount = IntArray(numStates)

        for (t in 0 until numFrames) {
            val s = path[t]
            if (s % 2 == 1 && states[s] >= 0) {
                if (stateFirst[s] < 0) stateFirst[s] = t
                stateLast[s] = t
                val sc = emit(t, s)
                stateScoreSum[s] += sc
                stateDeficitSum[s] += frameBest[t].toDouble() - sc
                stateCount[s]++
            }
        }

        val maxRelMs = windowDurationMs ?: (numFrames * frameDurationMs).roundToLong()
        val aligned = ArrayList<TimedWord>(wordRanges.size)
        var prevEndAbs = windowStartMs

        for (range in wordRanges) {
            if (range == null) continue
            var valid = true
            var totalScore = 0.0
            var totalDeficit = 0.0
            var totalCount = 0
            var s = range.firstState
            while (s <= range.lastState) {
                if (stateFirst[s] < 0) {
                    valid = false
                    break
                }
                totalScore += stateScoreSum[s]
                totalDeficit += stateDeficitSum[s]
                totalCount += stateCount[s]
                s += 2
            }
            if (!valid || totalCount == 0) continue

            val startFrame = stateFirst[range.firstState]
            val endFrame = stateLast[range.lastState]
            if (endFrame < startFrame) continue

            val meanScore = totalScore / totalCount
            val meanDeficit = totalDeficit / totalCount
            if (meanScore < minMeanLogProb || meanDeficit > maxLogProbDeficit) continue

            val relStart = (startFrame * frameDurationMs).roundToLong()
            val relEnd = minOf(maxRelMs, ((endFrame + 1) * frameDurationMs).roundToLong())
            val absStart = maxOf(prevEndAbs, windowStartMs + relStart)
            var absEnd = maxOf(absStart + 10L, windowStartMs + relEnd)
            if (windowDurationMs != null) {
                absEnd = minOf(windowStartMs + maxRelMs, absEnd)
            }
            if (absEnd <= absStart) continue

            aligned.add(
                TimedWord(
                    startMs = absStart,
                    endMs = absEnd,
                    fromUtf16 = range.fromUtf16,
                    toUtf16 = range.toUtf16,
                    origin = WordOrigin.ALIGNED,
                ),
            )
            prevEndAbs = absEnd
        }

        return aligned
    }

    /** Нормализовать логиты в log-вероятности (log-softmax по каждой строке). */
    fun logSoftmax(logits: Array<FloatArray>): Array<FloatArray> {
        return Array(logits.size) { t ->
            val row = logits[t]
            var maxVal = Float.NEGATIVE_INFINITY
            for (v in row) if (v > maxVal) maxVal = v
            var sumExp = 0.0
            for (v in row) sumExp += exp((v - maxVal).toDouble())
            val lse = maxVal + ln(sumExp).toFloat()
            FloatArray(row.size) { i -> row[i] - lse }
        }
    }

    private data class WordSpan(val word: String, val fromUtf16: Int, val toUtf16: Int)
    private data class WordStateRange(
        val firstState: Int,
        val lastState: Int,
        val fromUtf16: Int,
        val toUtf16: Int,
    )

    private fun extractWordSpans(text: String): List<WordSpan> {
        val result = ArrayList<WordSpan>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && text[i].isWhitespace()) i++
            if (i >= n) break
            val start = i
            while (i < n && !text[i].isWhitespace()) i++
            result.add(WordSpan(text.substring(start, i), start, i))
        }
        return result
    }

    private fun cleanWord(raw: String, allowCase: Boolean, hasYo: Boolean): String {
        var start = 0
        var end = raw.length
        while (start < end && isPunctOrSymbol(raw[start])) start++
        while (end > start && isPunctOrSymbol(raw[end - 1])) end--
        var core = raw.substring(start, end)
        if (!allowCase) core = core.lowercase()
        if (!hasYo) core = core.replace('ё', 'е').replace('Ё', 'Е')
        return core
    }

    private fun tokenizeWord(
        word: String,
        tokenToId: Map<String, Int>,
        isBpe: Boolean,
        maxPieceLen: Int,
    ): List<Int> {
        if (word.isEmpty()) return emptyList()
        val target = if (isBpe) "${Vocabulary.WORD_SEPARATOR}$word" else word
        val ids = ArrayList<Int>()
        var pos = 0
        while (pos < target.length) {
            var matchedId = -1
            var matchedLen = 0
            val upper = minOf(target.length, pos + maxPieceLen)
            for (end in upper downTo pos + 1) {
                val id = tokenToId[target.substring(pos, end)]
                if (id != null) {
                    matchedId = id
                    matchedLen = end - pos
                    break
                }
            }
            if (matchedId < 0) {
                if (isBpe && pos == 0 && target[0] == Vocabulary.WORD_SEPARATOR[0]) {
                    pos = 1
                    continue
                }
                if (isPunctOrSymbol(target[pos])) {
                    pos++
                    continue
                }
                return emptyList()
            }
            ids.add(matchedId)
            pos += matchedLen
        }
        return ids
    }

    private fun isPunctOrSymbol(ch: Char): Boolean {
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
}

/**
 * ONNX CTC-выравниватель для Android: запускает совместимую CTC-модель по
 * log-mel признакам окна и возвращает [TimedWord] с ``WordOrigin.ALIGNED``.
 *
 * На слабых устройствах создаётся после ``close()`` основной модели v4.
 */
class CtcWordAligner(
    modelPath: String,
    private val vocabulary: Vocabulary,
    private val frameDurationMs: Double = WordAlignment.DEFAULT_FRAME_DURATION_MS,
    intraOpThreads: Int = 2,
) : AutoCloseable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = environment.createSession(
        modelPath,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(intraOpThreads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        },
    )

    val melBins: Int = 64

    fun align(
        text: String,
        features: Array<FloatArray>,
        windowStartMs: Long,
        windowDurationMs: Long? = null,
    ): List<TimedWord> {
        if (text.isBlank() || features.isEmpty()) return emptyList()
        val frames = features.size
        require(features[0].size == melBins) {
            "ожидалось $melBins мел-каналов, получено ${features[0].size}"
        }
        val input = FloatArray(melBins * frames)
        for (frame in 0 until frames) {
            val row = features[frame]
            for (mel in 0 until melBins) {
                input[mel * frames + frame] = row[mel]
            }
        }

        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            longArrayOf(1, melBins.toLong(), frames.toLong()),
        ).use { featuresTensor ->
            OnnxTensor.createTensor(
                environment,
                LongBuffer.wrap(longArrayOf(frames.toLong())),
                longArrayOf(1),
            ).use { lengthsTensor ->
                session.run(mapOf("features" to featuresTensor, "feature_lengths" to lengthsTensor))
                    .use { result ->
                        val logProbsTensor = result.get("log_probs").get() as OnnxTensor
                        @Suppress("UNCHECKED_CAST")
                        val raw = logProbsTensor.value as Array<Array<FloatArray>>
                        val normalized = WordAlignment.logSoftmax(raw[0])
                        return WordAlignment.alignLogProbs(
                            text = text,
                            logProbs = normalized,
                            vocabulary = vocabulary,
                            frameDurationMs = frameDurationMs,
                            windowStartMs = windowStartMs,
                            windowDurationMs = windowDurationMs,
                        )
                    }
            }
        }
    }

    override fun close() {
        session.close()
    }
}
