package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/** Результат сегментации: вероятности по окнам, кадрам и трём локальным спикерам. */
class SegmentationResult(
    /** окна × кадры × 3 */
    val probabilities: Array<Array<FloatArray>>,
    val windowStarts: DoubleArray,
    val frameStep: Double,
    val audioDuration: Double,
) {
    val windows: Int get() = probabilities.size
    val frames: Int get() = if (probabilities.isEmpty()) 0 else probabilities[0].size
}

/**
 * Сегментация pyannote (powerset, 3 спикера) через ONNX Runtime.
 *
 * Контракт снят с экспорта `onnx-community/pyannote-segmentation-3.0`:
 * вход `input_values` — (1, 1, 160000), то есть ровно 10 секунд; выход
 * `logits` — (1, 590, 7) в лог-домене. Семь классов powerset разворачиваются
 * в три дорожки: это позволяет видеть перекрытие речи, а не схлопывать его.
 *
 * Окна идут с перекрытием 5 секунд: граница реплики почти всегда попадает
 * в перекрытие, и без него список спикеров рвётся на стыках.
 */
class SpeakerSegmentation(
    modelPath: String,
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

    fun segment(samples: FloatArray, sampleRate: Int = SAMPLE_RATE, progress: (Int, Int) -> Unit = { _, _ -> }): SegmentationResult =
        segment(AudioClip(samples, sampleRate), progress)

    fun segment(clip: PcmSource, progress: (Int, Int) -> Unit = { _, _ -> }): SegmentationResult {
        val sampleRate = clip.sampleRate
        val windowSize = (WINDOW_SECONDS * sampleRate).toInt()
        val stepSize = ((WINDOW_SECONDS - OVERLAP_SECONDS) * sampleRate).toInt()
        val stop = maxOf(1, clip.sampleCount - (OVERLAP_SECONDS * sampleRate).toInt())
        val starts = (0 until stop step stepSize).toList().ifEmpty { listOf(0) }

        val windows = ArrayList<Array<FloatArray>>(starts.size)
        progress(0, starts.size)
        for (start in starts) {
            val available = minOf(windowSize, clip.sampleCount - start)
            val window = clip.read(start, start + available)
            val input = if (available == windowSize) window else window.copyOf(windowSize)

            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(input),
                longArrayOf(1, 1, windowSize.toLong()),
            ).use { tensor ->
                session.run(mapOf("input_values" to tensor)).use { output ->
                    val logits = (output.get("logits").get() as OnnxTensor)
                    windows.add(expandPowerset(readLogits(logits)))
                }
            }
            progress(windows.size, starts.size)
        }

        return SegmentationResult(
            probabilities = windows.toTypedArray(),
            windowStarts = DoubleArray(starts.size) { starts[it].toDouble() / sampleRate },
            frameStep = FRAME_STRIDE_SAMPLES.toDouble() / sampleRate,
            audioDuration = clip.durationSeconds,
        )
    }

    /** logits (1, frames, 7) → exp → три дорожки спикеров. */
    private fun readLogits(tensor: OnnxTensor): Array<FloatArray> {
        val value = tensor.value
        val frames = when (value) {
            is Array<*> -> (value[0] as Array<*>).size
            else -> error("неожиданная форма logits: ${value::class.java.name}")
        }
        val rows = Array(frames) { FloatArray(7) }
        val batch = (value as Array<*>)[0] as Array<*>
        for (frame in 0 until frames) {
            val row = batch[frame] as FloatArray
            for (cls in 0 until 7) rows[frame][cls] = kotlin.math.exp(row[cls])
        }
        return rows
    }

    private fun expandPowerset(probabilities: Array<FloatArray>): Array<FloatArray> =
        Array(probabilities.size) { frame ->
            val p = probabilities[frame]
            floatArrayOf(
                p[1] + p[4] + p[5],
                p[2] + p[4] + p[6],
                p[3] + p[5] + p[6],
            )
        }

    override fun close() {
        session.close()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SECONDS = 10.0
        const val OVERLAP_SECONDS = 5.0
        const val FRAME_STRIDE_SAMPLES = 270
        const val LOCAL_SPEAKERS = 3
    }
}
