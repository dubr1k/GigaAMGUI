package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Silero VAD v5 через ONNX Runtime.
 *
 * Кадрирование повторяет onnx-asr: 64 сэмпла контекста плюс 512 новых, то
 * есть вход модели — 576 значений, состояние 2×1×128 переносится между
 * кадрами. Модель (1,25 МБ) в репозитории не хранится: путь передаётся при
 * создании, веса скачиваются при первом запуске приложения.
 */
class SileroVad(
    modelPath: String,
    intraOpThreads: Int = 1,
) : VadDetector, AutoCloseable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = environment.createSession(
        modelPath,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(intraOpThreads)
            setInterOpNumThreads(1)
        },
    )

    override val frameDurationSeconds: Double = VadSegmentation.FRAME_DURATION_SECONDS

    override fun speechProbabilities(samples: FloatArray, sampleRate: Int): FloatArray {
        require(sampleRate == VadSegmentation.SAMPLE_RATE) {
            "Silero VAD в этой сборке рассчитан на 16 кГц, получено $sampleRate"
        }
        if (samples.isEmpty()) return FloatArray(0)

        val hop = VadSegmentation.HOP_SIZE
        val context = VadSegmentation.CONTEXT_SIZE
        val frameLength = context + hop
        val probabilities = ArrayList<Float>()

        var state = FloatArray(2 * 128)

        // Первый кадр: 64 нуля контекста перед началом записи.
        val first = FloatArray(frameLength)
        samples.copyInto(first, destinationOffset = context, startIndex = 0, endIndex = minOf(hop, samples.size))
        val firstInference = infer(first, state)
        probabilities.add(firstInference.first)
        state = firstInference.second

        var offset = hop - context
        while (offset + frameLength <= samples.size) {
            val frame = samples.copyOfRange(offset, offset + frameLength)
            val inference = infer(frame, state)
            probabilities.add(inference.first)
            state = inference.second
            offset += hop
        }

        val tail = samples.size % hop
        if (tail != 0 && samples.size > hop) {
            val chunkStart = samples.size - tail - context
            val frame = FloatArray(frameLength)
            samples.copyInto(frame, destinationOffset = 0, startIndex = chunkStart, endIndex = samples.size)
            probabilities.add(infer(frame, state).first)
        }

        return probabilities.toFloatArray()
    }

    private fun infer(frame: FloatArray, state: FloatArray): Pair<Float, FloatArray> {
        val inputShape = longArrayOf(1, frame.size.toLong())
        val stateShape = longArrayOf(2, 1, 128)

        OnnxTensor.createTensor(environment, FloatBuffer.wrap(frame), inputShape).use { input ->
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(state), stateShape).use { stateTensor ->
                OnnxTensor.createTensor(
                    environment,
                    LongBuffer.wrap(longArrayOf(VadSegmentation.SAMPLE_RATE.toLong())),
                    longArrayOf(),
                ).use { sampleRate ->
                    val result = session.run(
                        mapOf("input" to input, "state" to stateTensor, "sr" to sampleRate),
                    )
                    result.use {
                        val output = it.get("output").get() as OnnxTensor
                        val newState = it.get("stateN").get() as OnnxTensor
                        val probability = (output.value as Array<FloatArray>)[0][0]
                        val stateValue = newState.value as Array<Array<FloatArray>>
                        val flat = FloatArray(2 * 128)
                        for (dim0 in 0 until 2) {
                            stateValue[dim0][0].copyInto(flat, destinationOffset = dim0 * 128)
                        }
                        return probability to flat
                    }
                }
            }
        }
    }

    override fun close() {
        session.close()
    }
}
