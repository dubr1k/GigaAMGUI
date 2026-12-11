package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * GigaAM v3 CTC (e2e) через ONNX Runtime: признаки → log-вероятности →
 * жадное декодирование.
 *
 * Контракт модели снят с самого экспорта: вход `features` — (batch, 64, time),
 * то есть признаки транспонируются относительно привычного «кадры × каналы»;
 * `feature_lengths` — число кадров; выход `log_probs` — (batch, time, 257),
 * где 256 — blank.
 *
 * Модель — INT8-экспорт (`v3_e2e_ctc.int8.onnx`, 225 МБ). Весов в
 * репозитории нет: путь передаётся при создании.
 */
class GigaAmCtcRecognizer(
    modelPath: String,
    private val vocabulary: Vocabulary,
    intraOpThreads: Int = 2,
) : Recognizer, AutoCloseable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = environment.createSession(
        modelPath,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(intraOpThreads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        },
    )

    /** Число мел-каналов, которое ждёт модель. */
    val melBins: Int = 64

    /**
     * Распознаёт окно. [features] — кадры × мел-каналы, как их отдаёт
     * `LogMelFeatures`.
     */
    override fun recognize(features: Array<FloatArray>): RecognitionResult {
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

        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, melBins.toLong(), frames.toLong()))
            .use { featuresTensor ->
                OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(frames.toLong())), longArrayOf(1))
                    .use { lengthsTensor ->
                        session.run(mapOf("features" to featuresTensor, "feature_lengths" to lengthsTensor))
                            .use { result ->
                                val logProbs = result.get("log_probs").get() as OnnxTensor
                                val values = logProbs.value as Array<Array<FloatArray>>
                                val outputFrames = values[0].size
                                val tokens = CtcDecoder.decode(
                                    frames = values[0],
                                    classes = vocabulary.size,
                                    blankIndex = vocabulary.blankIndex,
                                )
                                return RecognitionResult(
                                    tokens = tokens.toIntArray(),
                                    text = vocabulary.decode(tokens),
                                    inputFrames = frames,
                                    outputFrames = outputFrames,
                                )
                            }
                    }
            }
    }

    override fun close() {
        session.close()
    }
}
