package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.roundToLong

/**
 * GigaAM v3 CTC (e2e) и Multilingual CTC через ONNX Runtime: признаки →
 * log-вероятности → жадное декодирование с сохранением границ серий токенов.
 *
 * Контракт модели снят с самого экспорта: вход `features` — (batch, 64, time),
 * то есть признаки транспонируются относительно привычного «кадры × каналы»;
 * `feature_lengths` — число кадров; выход `log_probs` — (batch, time, V),
 * где последний класс — blank.
 */
class GigaAmCtcRecognizer(
    modelPath: String,
    private val vocabulary: Vocabulary,
    intraOpThreads: Int = 2,
    private val frameDurationMs: Double = RecognitionResult.DEFAULT_FRAME_DURATION_MS,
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
                                @Suppress("UNCHECKED_CAST")
                                val values = logProbs.value as Array<Array<FloatArray>>
                                val outputFrames = values[0].size
                                val decoded = CtcDecoder.decodeWithFrames(
                                    frames = values[0],
                                    classes = vocabulary.size,
                                    blankIndex = vocabulary.blankIndex,
                                )
                                val tokenIds = IntArray(decoded.size) { decoded[it].token }
                                val startFrames = IntArray(decoded.size) { decoded[it].startFrame }
                                val endFrames = IntArray(decoded.size) { decoded[it].endFrame }
                                val windowDurationMs = (outputFrames * frameDurationMs).roundToLong()
                                val words = vocabulary.buildTimedWords(
                                    tokenIds = tokenIds,
                                    tokenStartFrames = startFrames,
                                    tokenEndFrames = endFrames,
                                    frameDurationMs = frameDurationMs,
                                    windowDurationMs = windowDurationMs,
                                    filterBlank = true,
                                )
                                return RecognitionResult(
                                    tokens = tokenIds,
                                    text = vocabulary.decode(tokenIds.toList()),
                                    inputFrames = frames,
                                    outputFrames = outputFrames,
                                    tokenStartFrames = startFrames,
                                    tokenEndFrames = endFrames,
                                    frameDurationMs = frameDurationMs,
                                    words = words,
                                )
                            }
                    }
            }
    }

    override fun close() {
        session.close()
    }
}
