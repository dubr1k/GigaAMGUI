package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * GigaAM v4 / Multilingual v2 (RNN-T) через ONNX Runtime.
 *
 * Экспорт разделён на две модели: `encoder` принимает признаки (batch, 64, time)
 * и отдаёт спроецированные выходы (1, batch, frames, 320), а `advance` делает
 * жадное RNN-T-декодирование внутри графа и возвращает готовые индексы
 * токенов (steps, 1, batch). Поэтому предиктор и joint на стороне Kotlin не
 * нужны — важно только правильно разложить тензоры и отбросить паддинг −1.
 *
 * Словарь — куски SentencePiece с префиксом `▁` (1024 куска у v4): текст
 * собирается склейкой кусков, без отдельного токенизатора.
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

                    val projected = head.value as Array<Array<Array<FloatArray>>>
                    val outputFrames = projected[0][0].size

                    for (fraction in fractions) {
                        val limit = (stepCount * fraction).toLong().coerceIn(1L, stepCount)
                        OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(limit)), longArrayOf(1)).use { lengths ->
                            advance.run(mapOf("projected" to head, "lengths" to lengths)).use { result ->
                                emit(vocabulary.render(readTokens(result.get("tokens").get() as OnnxTensor).toList()))
                            }
                        }
                    }
                    OnnxTensor.createTensor(
                        environment,
                        LongBuffer.wrap(longArrayOf(stepCount)),
                        longArrayOf(1),
                    ).use { lengths ->
                        advance.run(mapOf("projected" to head, "lengths" to lengths)).use { result ->
                            val tokens = readTokens(result.get("tokens").get() as OnnxTensor)
                            return RecognitionResult(
                                tokens = tokens,
                                text = vocabulary.render(tokens.toList()),
                                inputFrames = frames,
                                outputFrames = outputFrames,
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

    /** Индексы токенов без паддинга: экспорт помечает пустые шаги числом −1. */
    private fun readTokens(tensor: OnnxTensor): IntArray {
        val builder = ArrayList<Int>()
        when (val value = tensor.value) {
            // tokens: [steps, heads, batch]; пунктированная голова — нулевая.
            // В ORT-Java последняя ось разворачивается в LongArray, поэтому
            // batch=1 выглядит как Array<Array<LongArray>>.
            is Array<*> -> for (step in value) {
                val heads = step as? Array<*> ?: continue
                val head = heads.getOrNull(0) ?: continue
                when (head) {
                    is LongArray -> for (token in head) if (token >= 0) builder.add(token.toInt())
                    is Array<*> -> for (batch in head) {
                        val row = batch as? LongArray ?: continue
                        for (token in row) if (token >= 0) builder.add(token.toInt())
                    }
                }
            }

            is LongArray -> value.filter { it >= 0 }.forEach { builder.add(it.toInt()) }
            else -> error("неожиданный тип выходного тензора: ${value::class.java.name}")
        }
        return builder.toIntArray()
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
}
