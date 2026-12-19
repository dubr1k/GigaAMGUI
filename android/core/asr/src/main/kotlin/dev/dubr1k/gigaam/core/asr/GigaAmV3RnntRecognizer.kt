package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.roundToLong

/**
 * GigaAM v3 (e2e RNN-T) через ONNX Runtime: три отдельных INT8-графа.
 *
 * Экспорт `istupakov/gigaam-v3-onnx` разрезан на части, и каждая ждёт свою
 * раскладку — перепутать её легко, а текст после этого тихо рассыпается:
 *
 * - `encoder`: `audio_signal` (1, 64, кадры) — мел-каналы по первой оси, время
 *   последним; `length` (1) int64 — число кадров. На выходе `encoded`
 *   (1, 768, кадры энкодера) и `encoded_len` (1) int32.
 * - `decoder`: `x` (1, 1) int64 — предыдущий токен, `h.1` и `c.1` (1, 1, 320) —
 *   состояние LSTM. На выходе `dec` (1, 1, 320) и новые `h`, `c`.
 * - `joint`: `enc` (1, 768, 1) и `dec` (1, 320, 1) — без оси батча в конце:
 *   выход декодера приходит как (1, 1, 320) и перекладывается в (1, 320, 1).
 *   На выходе `joint` (1, 1, 1, 1025) — log-вероятности.
 *
 * Жадное декодирование — как в `gigaam/decoding.py`: на каждом кадре энкодера
 * до [maxTokensPerStep] символов, blank закрывает кадр. Состояние предиктора
 * обновляется только на выданном символе: на blank оно обязано остаться
 * прежним, иначе гипотеза расходится с эталоном.
 *
 * Первый шаг предиктора идёт с blank-токеном и нулевым состоянием: у
 * `nn.Embedding(..., padding_idx=blank)` строка blank — нулевой вектор, ровно
 * то, что эталон подаёт как «нет входного токена».
 *
 * Словарь — куски SentencePiece (`▁` вместо пробела), blank — последний
 * индекс файла словаря.
 */
class GigaAmV3RnntRecognizer(
    encoderPath: String,
    decoderPath: String,
    jointPath: String,
    private val vocabulary: Vocabulary,
    intraOpThreads: Int = 2,
    /** Предел символов на кадр: `max_tokens_per_step` из `config.json` экспорта. */
    private val maxTokensPerStep: Int = MAX_TOKENS_PER_STEP,
) : Recognizer, AutoCloseable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()

    private val options: OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(intraOpThreads)
        setInterOpNumThreads(1)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }

    private val sessions: Sessions = openSessions(encoderPath, decoderPath, jointPath)

    private val encoder: OrtSession = sessions.encoder
    private val decoder: OrtSession = sessions.decoder
    private val joint: OrtSession = sessions.joint

    /** Число мел-каналов, которое ждёт энкодер. */
    val melBins: Int = encoder.inputInfo.dimension("audio_signal", 1) ?: DEFAULT_MEL_BINS

    /** Размер состояния предиктора (320 у v3). */
    private val predHidden: Int = decoder.inputInfo.dimension("h.1", 2) ?: DEFAULT_PRED_HIDDEN

    /** Ширина выхода энкодера (768 у v3). */
    private val encHidden: Int = joint.inputInfo.dimension("enc", 1) ?: DEFAULT_ENC_HIDDEN

    /** Число классов joint: blank — последний из них. */
    private val classes: Int = joint.outputInfo.dimension("joint", LAST_DIMENSION) ?: vocabulary.size

    /** blank в RNN-T — последний класс (`RNNTDecoder.blank_id = num_classes - 1`). */
    private val blank: Int = classes - 1

    init {
        try {
            require(maxTokensPerStep > 0) { "предел символов на кадр должен быть положительным" }
            require(vocabulary.size == classes) {
                "словарь на ${vocabulary.size} токенов не совпал с $classes классами joint: " +
                    "словарь и веса от разных моделей"
            }
            require(vocabulary.blankIndex == blank) {
                "blank словаря (${vocabulary.blankIndex}) не совпал с последним классом joint ($blank)"
            }
        } catch (failure: IllegalArgumentException) {
            // Словарь не от этой модели: нативные сессии уже открыты, закрываем.
            close()
            throw failure
        }
    }

    override fun recognize(features: Array<FloatArray>): RecognitionResult {
        require(features.isNotEmpty()) { "пустые признаки" }
        val frames = features.size
        require(features[0].size == melBins) {
            "ожидалось $melBins мел-каналов, получено ${features[0].size}"
        }

        // (кадры, 64) → (1, 64, кадры): мел-канал становится медленной осью.
        val signal = FloatArray(melBins * frames)
        for (frame in 0 until frames) {
            val row = features[frame]
            require(row.size == melBins) {
                "кадр $frame: ожидалось $melBins мел-каналов, получено ${row.size}"
            }
            for (mel in 0 until melBins) {
                signal[mel * frames + frame] = row[mel]
            }
        }

        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(signal),
            longArrayOf(1, melBins.toLong(), frames.toLong()),
        ).use { signalTensor ->
            OnnxTensor.createTensor(
                environment,
                LongBuffer.wrap(longArrayOf(frames.toLong())),
                longArrayOf(1),
            ).use { lengthTensor ->
                encoder.run(mapOf("audio_signal" to signalTensor, "length" to lengthTensor)).use { encoded ->
                    val encodedBuffer = (encoded.get("encoded").get() as OnnxTensor).getFloatBuffer()
                    val encodedLength = (encoded.get("encoded_len").get() as OnnxTensor).getIntBuffer().get(0)

                    // Шаг оси времени — физический размер тензора, а не
                    // `encoded_len`: после субдискретизации в нём остаётся запас
                    // кадров, и читать по длине значило бы съезжать по строкам.
                    val stride = encodedBuffer.capacity() / encHidden
                    val encodedFrames = encodedLength.coerceIn(0, stride)

                    return decode(
                        encoded = encodedBuffer,
                        stride = stride,
                        encodedFrames = encodedFrames,
                        inputFrames = frames,
                    )
                }
            }
        }
    }

    /**
     * Жадный проход по кадрам энкодера.
     *
     * Тензоры предиктора и joint создаются один раз на окно, а не на символ.
     * Буферы под ними прямые: ORT читает их без копии, поэтому состояние
     * переписывается на месте и копий входа на шаге не остаётся.
     */
    private fun decode(encoded: FloatBuffer, stride: Int, encodedFrames: Int, inputFrames: Int): RecognitionResult {
        if (encodedFrames == 0) {
            return RecognitionResult(IntArray(0), "", inputFrames, 0)
        }
        val tokens = ArrayList<Int>(encodedFrames)
        val tokenFrames = ArrayList<Int>(encodedFrames)
        val opened = ArrayList<OnnxTensor>(TENSORS_PER_STEP)
        try {
            val step = Prediction(opened)
            for (frame in 0 until encodedFrames) {
                step.loadFrame(encoded, stride, frame)
                for (symbol in 0 until maxTokensPerStep) {
                    val token = step.advance()
                    if (token == blank) break
                    tokens.add(token)
                    tokenFrames.add(frame)
                }
            }
        } finally {
            for (tensor in opened) tensor.close()
        }

        val tokenIds = tokens.toIntArray()
        val startFrames = tokenFrames.toIntArray()
        val frameDurationMs = RecognitionResult.DEFAULT_FRAME_DURATION_MS
        val windowDurationMs = (encodedFrames * frameDurationMs).roundToLong()
        val words = vocabulary.buildTimedWords(
            tokenIds = tokenIds,
            tokenStartFrames = startFrames,
            tokenEndFrames = null,
            frameDurationMs = frameDurationMs,
            windowDurationMs = windowDurationMs,
            filterBlank = false,
        )
        return RecognitionResult(
            tokens = tokenIds,
            text = vocabulary.render(tokens),
            inputFrames = inputFrames,
            outputFrames = encodedFrames,
            tokenStartFrames = startFrames,
            tokenEndFrames = null,
            frameDurationMs = frameDurationMs,
            words = words,
        )
    }

    /**
     * Состояние RNN-T-шага на одно окно: прямые буферы под входы трёх графов и
     * тензоры-обёртки над ними.
     *
     * Тензоры регистрируются в [opened] сразу при создании: если создание
     * упадёт на середине, вызывающий закроет уже открытые.
     */
    private inner class Prediction(private val opened: MutableList<OnnxTensor>) {

        private val tokenBuffer = nativeLongBuffer(1)
        private val hiddenBuffer = nativeFloatBuffer(predHidden)
        private val cellBuffer = nativeFloatBuffer(predHidden)
        private val encBuffer = nativeFloatBuffer(encHidden)
        private val decBuffer = nativeFloatBuffer(predHidden)

        private val tokenTensor = own(OnnxTensor.createTensor(environment, tokenBuffer, longArrayOf(1, 1)))
        private val hiddenTensor =
            own(OnnxTensor.createTensor(environment, hiddenBuffer, longArrayOf(1, 1, predHidden.toLong())))
        private val cellTensor =
            own(OnnxTensor.createTensor(environment, cellBuffer, longArrayOf(1, 1, predHidden.toLong())))
        private val encTensor =
            own(OnnxTensor.createTensor(environment, encBuffer, longArrayOf(1, encHidden.toLong(), 1)))
        private val decTensor =
            own(OnnxTensor.createTensor(environment, decBuffer, longArrayOf(1, predHidden.toLong(), 1)))

        private val decoderFeed = mapOf("x" to tokenTensor, "h.1" to hiddenTensor, "c.1" to cellTensor)
        private val jointFeed = mapOf("enc" to encTensor, "dec" to decTensor)

        init {
            // Буферы нулевые с рождения: состояние LSTM стартует с нулей, а
            // первый вход предиктора — blank (его эмбеддинг тоже нулевой).
            tokenBuffer.put(0, blank.toLong())
        }

        /** Кадр энкодера (1, 768, stride) → вход joint (1, 768, 1). */
        fun loadFrame(encoded: FloatBuffer, stride: Int, frame: Int) {
            for (channel in 0 until encHidden) {
                encBuffer.put(channel, encoded.get(channel * stride + frame))
            }
        }

        /**
         * Один шаг предиктора и joint. Возвращает выданный токен или blank;
         * на blank состояние предиктора не двигается.
         */
        fun advance(): Int {
            var token = blank
            decoder.run(decoderFeed).use { predicted ->
                val dec = predicted.get("dec").get() as OnnxTensor
                // (1, 1, 320) → (1, 320, 1): joint ждёт время последней осью.
                val decValues = dec.getFloatBuffer()
                for (index in 0 until predHidden) {
                    decBuffer.put(index, decValues.get(index))
                }

                joint.run(jointFeed).use { scored ->
                    token = argmax((scored.get("joint").get() as OnnxTensor).getFloatBuffer())
                    if (token == blank) return@use

                    // Состояние сдвигается только вместе с символом.
                    val hidden = (predicted.get("h").get() as OnnxTensor).getFloatBuffer()
                    val cell = (predicted.get("c").get() as OnnxTensor).getFloatBuffer()
                    for (index in 0 until predHidden) {
                        hiddenBuffer.put(index, hidden.get(index))
                        cellBuffer.put(index, cell.get(index))
                    }
                    tokenBuffer.put(0, token.toLong())
                }
            }
            return token
        }

        private fun own(tensor: OnnxTensor): OnnxTensor {
            opened.add(tensor)
            return tensor
        }
    }

    /** argmax по классам joint; blank участвует наравне с остальными. */
    private fun argmax(scores: FloatBuffer): Int {
        var best = 0
        var bestValue = scores.get(0)
        for (index in 1 until classes) {
            val value = scores.get(index)
            if (value > bestValue) {
                bestValue = value
                best = index
            }
        }
        return best
    }

    /** Прямой буфер в порядке платформы: ORT читает такой без копии. */
    private fun nativeFloatBuffer(size: Int): FloatBuffer =
        ByteBuffer.allocateDirect(size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun nativeLongBuffer(size: Int): LongBuffer =
        ByteBuffer.allocateDirect(size * Long.SIZE_BYTES).order(ByteOrder.nativeOrder()).asLongBuffer()

    override fun close() {
        encoder.close()
        decoder.close()
        joint.close()
        options.close()
    }

    /** Три сессии разом: без общего держателя сбой на второй оставил бы первую открытой. */
    private class Sessions(val encoder: OrtSession, val decoder: OrtSession, val joint: OrtSession)

    private fun openSessions(encoderPath: String, decoderPath: String, jointPath: String): Sessions {
        val opened = ArrayList<OrtSession>(SESSION_COUNT)
        try {
            opened.add(environment.createSession(encoderPath, options))
            opened.add(environment.createSession(decoderPath, options))
            opened.add(environment.createSession(jointPath, options))
        } catch (failure: Throwable) {
            for (session in opened) session.close()
            throw failure
        }
        return Sessions(opened[0], opened[1], opened[2])
    }

    companion object {
        /**
         * `max_tokens_per_step` из `config.json` закреплённой ревизии экспорта
         * (322c3b2). На тестовых клипах предел не срабатывает: те же 39 и 122
         * токена, что и при 10, — но контракт модели он задаёт.
         */
        const val MAX_TOKENS_PER_STEP: Int = 3

        private const val SESSION_COUNT = 3
        private const val TENSORS_PER_STEP = 5
        private const val DEFAULT_MEL_BINS = 64
        private const val DEFAULT_PRED_HIDDEN = 320
        private const val DEFAULT_ENC_HIDDEN = 768
        private const val LAST_DIMENSION = -1

        /** Размерность входа графа; null — граф её не объявил или она динамическая. */
        private fun Map<String, NodeInfo>.dimension(name: String, dimension: Int): Int? {
            val shape = (this[name]?.info as? TensorInfo)?.shape ?: return null
            val index = if (dimension == LAST_DIMENSION) shape.lastIndex else dimension
            val size = shape.getOrNull(index) ?: return null
            return if (size > 0) size.toInt() else null
        }
    }
}
