package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.roundToLong

/**
 * GigaAM v4 / Multilingual v2 (RNN-T) через ONNX Runtime.
 *
 * Экспорт разделён на две модели: `encoder` принимает признаки (batch, 64, time)
 * и отдаёт спроецированные выходы (1, batch, frames, 320), а `advance` делает
 * жадное RNN-T-декодирование внутри графа и возвращает готовые индексы
 * токенов (steps, heads, batch).
 *
 * - У **Multilingual v2** граф `advance` возвращает второй выход с номерами
 *   кадров энкодера той же формы (шаг 40 мс, как в `src/core/asr/zapformer_onnx.py`).
 *   Он считывается с той же маской `token >= 0` и той же нулевой головой.
 * - У **v4 RNN-T** закреплённый `rnnt_advance.onnx` имеет только один выход
 *   (`tokens`): номеров кадров в нём нет, и индекс шага токена нельзя
 *   трактовать как время. Для меток слов v4 используется выравниватель из
 *   [WordAlignment].
 */
class GigaAmRnntRecognizer(
    encoderPath: String,
    advancePath: String,
    private val vocabulary: Vocabulary,
    intraOpThreads: Int = 2,
    /** Размер one-hot вектора языка; 0 — энкодер его не требует (v4). */
    private val languageSlots: Int = 0,
    /** Слот языка: 0 — автоопределение, i+1 — i-й язык. */
    private val languageSlot: Int = 0,
    private val frameDurationMs: Double = RecognitionResult.DEFAULT_FRAME_DURATION_MS,
) : Recognizer, AutoCloseable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()

    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(intraOpThreads)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }

    private val encoder: OrtSession = environment.createSession(encoderPath, options)
    private val advance: OrtSession = environment.createSession(advancePath, options)

    /** Число мел-каналов, которое ждёт энкодер. */
    val melBins: Int = 64

    override fun recognize(features: Array<FloatArray>): RecognitionResult = decode(features, emptyList()) {}

    /** Префиксы на тех же выходах энкодера сохраняют контекст исходного окна. */
    fun prefixTexts(features: Array<FloatArray>, fractions: List<Double>): List<String> {
        val prefixes = mutableListOf<String>()
        val full = decode(features, fractions) { prefixes.add(it) }
        return prefixes + full.text
    }

    private fun decode(features: Array<FloatArray>, fractions: List<Double>, emit: (String) -> Unit): RecognitionResult {
        require(features.isNotEmpty()) { "пустые признаки" }
        val frames = features.size
        require(features[0].size == melBins) {
            "ожидалось $melBins мел-каналов, получено ${features[0].size}"
        }

        // (frames, 64) → (1, 64, frames)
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
        ).use { signal ->
            OnnxTensor.createTensor(
                environment,
                LongBuffer.wrap(longArrayOf(frames.toLong())),
                longArrayOf(1),
            ).use { length ->
                val feed = mutableMapOf<String, OnnxTensor>("audio_signal" to signal, "length" to length)
                val language = if (languageSlots > 0) {
                    OnnxTensor.createTensor(
                        environment,
                        FloatBuffer.wrap(languageVector()),
                        longArrayOf(1, languageSlots.toLong()),
                    ).also { feed["language_vector"] = it }
                } else {
                    null
                }

                try {
                    encoder.run(feed).use { encoded ->
                        val encodedLength = (encoded.get("encoded_len").get() as OnnxTensor)
                        val head = (encoded.get("head_outputs").get() as OnnxTensor)
                        val stepCount = readFirst(encodedLength)

                        @Suppress("UNCHECKED_CAST")
                        val projected = head.value as Array<Array<Array<FloatArray>>>
                        val outputFrames = projected[0][0].size
                        val validEncodedFrames = stepCount.toInt().coerceIn(0, outputFrames)

                        for (fraction in fractions) {
                            val limit = (stepCount * fraction).toLong().coerceIn(1L, stepCount)
                            OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(limit)), longArrayOf(1))
                                .use { lengths ->
                                    advance.run(mapOf("projected" to head, "lengths" to lengths)).use { result ->
                                        val extracted = extractTokensAndFrames(
                                            tokensValue = (result.get(0) as OnnxTensor).value,
                                            framesValue = null,
                                            encodedFrames = validEncodedFrames,
                                        )
                                        emit(vocabulary.render(extracted.tokens.toList()))
                                    }
                                }
                        }
                        OnnxTensor.createTensor(
                            environment,
                            LongBuffer.wrap(longArrayOf(stepCount)),
                            longArrayOf(1),
                        ).use { lengths ->
                            advance.run(mapOf("projected" to head, "lengths" to lengths)).use { result ->
                                val tokensTensor = result.get(0) as OnnxTensor
                                val framesTensor = if (result.size() >= 2) result.get(1) as? OnnxTensor else null
                                val extracted = extractTokensAndFrames(
                                    tokensValue = tokensTensor.value,
                                    framesValue = framesTensor?.value,
                                    encodedFrames = validEncodedFrames,
                                )
                                val windowDurationMs = (validEncodedFrames * frameDurationMs).roundToLong()
                                val words = if (extracted.frames != null) {
                                    vocabulary.buildTimedWords(
                                        tokenIds = extracted.tokens,
                                        tokenStartFrames = extracted.frames,
                                        tokenEndFrames = null,
                                        frameDurationMs = frameDurationMs,
                                        windowDurationMs = windowDurationMs,
                                        filterBlank = false,
                                        emissionLagMs = if (languageSlots > 0) 160L else 0L,
                                    )
                                } else {
                                    emptyList()
                                }
                                return RecognitionResult(
                                    tokens = extracted.tokens,
                                    text = vocabulary.render(extracted.tokens.toList()),
                                    inputFrames = frames,
                                    outputFrames = outputFrames,
                                    tokenStartFrames = extracted.frames,
                                    tokenEndFrames = null,
                                    frameDurationMs = frameDurationMs,
                                    words = words,
                                )
                            }
                        }
                    }
                } finally {
                    language?.close()
                }
            }
        }
    }

    /** One-hot языка: модель ждёт именно такой вектор, а не id языка. */
    private fun languageVector(): FloatArray = FloatArray(languageSlots).also { vector ->
        val slot = languageSlot.coerceIn(0, languageSlots - 1)
        vector[slot] = 1f
    }

    private fun readFirst(tensor: OnnxTensor): Long = when (val value = tensor.value) {
        is LongArray -> value.firstOrNull() ?: 0L
        is Array<*> -> (value.firstOrNull() as? LongArray)?.firstOrNull() ?: 0L
        else -> 0L
    }

    override fun close() {
        encoder.close()
        advance.close()
        options.close()
    }

    internal data class ExtractedAdvance(
        val tokens: IntArray,
        val frames: IntArray?,
    )

    companion object {
        /**
         * Извлечь токены (голова 0, batch 0, маска ``token >= 0``) и, при наличии
         * второго выхода ``advance`` (Multilingual v2), соответствующие номера кадров.
         *
         * Для графа с одним выходом (v4) ``frames`` всегда ``null``: индекс шага
         * токена никогда не подменяется номером кадра.
         */
        internal fun extractTokensAndFrames(
            tokensValue: Any,
            framesValue: Any?,
            encodedFrames: Int,
        ): ExtractedAdvance {
            val rawTokens = flattenHeadZero(tokensValue)
            val rawFrames = framesValue?.let { flattenHeadZero(it) }
            val hasMatchingFrames = rawFrames != null && rawFrames.size == rawTokens.size

            val tokensOut = ArrayList<Int>(rawTokens.size)
            val framesOut = if (hasMatchingFrames) ArrayList<Int>(rawTokens.size) else null
            var framesValid = hasMatchingFrames

            for (i in rawTokens.indices) {
                val tok = rawTokens[i]
                if (tok < 0L) continue
                tokensOut.add(tok.toInt())
                if (framesOut != null && framesValid) {
                    val f = rawFrames!![i].toInt()
                    if (f < 0 || (encodedFrames > 0 && f >= encodedFrames)) {
                        framesValid = false
                    } else {
                        framesOut.add(f)
                    }
                }
            }
            return ExtractedAdvance(
                tokens = tokensOut.toIntArray(),
                frames = if (framesValid && framesOut != null) framesOut.toIntArray() else null,
            )
        }

        /** Развернуть тензор `[steps, heads, batch]` (или 1D) по нулевой голове и batch 0. */
        private fun flattenHeadZero(value: Any): LongArray {
            val out = ArrayList<Long>()
            when (value) {
                is Array<*> -> for (step in value) {
                    val heads = step as? Array<*> ?: continue
                    val head = heads.getOrNull(0) ?: continue
                    when (head) {
                        is LongArray -> if (head.isNotEmpty()) out.add(head[0])
                        is IntArray -> if (head.isNotEmpty()) out.add(head[0].toLong())
                        is Array<*> -> {
                            val firstBatch = head.getOrNull(0)
                            when (firstBatch) {
                                is LongArray -> if (firstBatch.isNotEmpty()) out.add(firstBatch[0])
                                is IntArray -> if (firstBatch.isNotEmpty()) out.add(firstBatch[0].toLong())
                            }
                        }
                    }
                }

                is LongArray -> for (v in value) out.add(v)
                is IntArray -> for (v in value) out.add(v.toLong())
                else -> error("неожиданный тип выходного тензора: ${value::class.java.name}")
            }
            return out.toLongArray()
        }
    }
}
