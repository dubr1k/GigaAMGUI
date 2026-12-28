package dev.dubr1k.gigaam.core.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource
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

    fun speechProbabilities(samples: FloatArray, sampleRate: Int): FloatArray =
        speechProbabilities(AudioClip(samples, sampleRate))

    override fun speechProbabilities(clip: PcmSource): FloatArray {
        require(clip.sampleRate == VadSegmentation.SAMPLE_RATE) {
            "Silero VAD в этой сборке рассчитан на 16 кГц, получено ${clip.sampleRate}"
        }
        var state = FloatArray(2 * 128)
        return frameProbabilities(clip) { frame ->
            val (probability, next) = infer(frame, state)
            state = next
            probability
        }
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

/** Граница чтения не сбрасывает ни контекст Silero, ни состояние модели. */
internal fun frameProbabilities(clip: PcmSource, infer: (FloatArray) -> Float): FloatArray {
    val hop = VadSegmentation.HOP_SIZE
    val context = VadSegmentation.CONTEXT_SIZE
    val frame = FloatArray(context + hop)
    val count = (clip.sampleCount.toLong() + hop - 1) / hop
    val probabilities = FloatArray(count.toInt())
    var index = 0
    for (start in 0 until clip.sampleCount step 32 * hop) {
        val block = clip.read(start, start + minOf(32 * hop, clip.sampleCount - start))
        for (offset in block.indices step hop) {
            if (Thread.interrupted()) throw InterruptedException()
            val available = minOf(hop, block.size - offset)
            block.copyInto(frame, context, offset, offset + available)
            if (available < hop) frame.fill(0f, context + available)
            probabilities[index++] = infer(frame)
            frame.copyInto(frame, 0, hop, hop + context)
        }
    }
    return probabilities
}
