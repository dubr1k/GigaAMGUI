package dev.dubr1k.gigaam.core.diarization

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/** Эмбеддинги по локальным спикерам: строки окон × 3, невалидные помечены. */
class EmbeddingResult(
    val embeddings: Array<FloatArray>,
    val valid: BooleanArray,
    val windowIndices: IntArray,
    val localSpeakers: IntArray,
)

/**
 * Эмбеддинги диктора через WeSpeaker (resnet34, VoxCeleb).
 *
 * Считаются не по всему окну, а по вырезанной активной речи спикера: если
 * заглушить остальное нулями, статистики CMN посчитаются по тишине и
 * эмбеддинги разных людей стянутся к «эмбеддингу тишины».
 */
class SpeakerEmbeddings(
    modelPath: String,
    intraOpThreads: Int = 2,
    private val threshold: Float = 0.5f,
    private val minSpeechSeconds: Double = 0.5,
    private val sampleRate: Int = 16_000,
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
    private val features = WespeakerFeatures(sampleRate)

    fun extract(samples: FloatArray, segmentation: SegmentationResult): EmbeddingResult {
        val windows = segmentation.windows
        val local = SpeakerSegmentation.LOCAL_SPEAKERS
        val rows = windows * local
        val valid = BooleanArray(rows)
        val windowIndices = IntArray(rows) { it / local }
        val localSpeakers = IntArray(rows) { it % local }
        val minSamples = maxOf(1, (minSpeechSeconds * sampleRate).toInt())
        val frameSamples = maxOf(1, Math.round(segmentation.frameStep * sampleRate).toInt())

        val chunks = ArrayList<FloatArray>()
        val chunkRows = ArrayList<Int>()

        for (row in 0 until rows) {
            val window = windowIndices[row]
            val speaker = localSpeakers[row]
            val frames = segmentation.probabilities[window]
            var speechFrames = 0
            val mask = BooleanArray(frames.size)
            for (frame in frames.indices) {
                if (frames[frame][speaker] >= threshold) {
                    mask[frame] = true
                    speechFrames++
                }
            }
            if (speechFrames * segmentation.frameStep < minSpeechSeconds) continue

            val start = (segmentation.windowStarts[window] * sampleRate).toInt()
            val maskLength = mask.size * frameSamples
            val end = minOf(samples.size, start + maskLength)
            if (end <= start) continue

            val picked = ArrayList<Float>((end - start))
            var offset = 0
            for (sample in start until end) {
                val frame = offset / frameSamples
                if (frame < mask.size && mask[frame]) picked.add(samples[sample])
                offset++
            }
            if (picked.size < minSamples) continue

            valid[row] = true
            chunkRows.add(row)
            chunks.add(picked.toFloatArray())
        }

        val dimension = EMBEDDING_DIM
        val embeddings = Array(rows) { FloatArray(dimension) }
        if (chunks.isNotEmpty()) {
            val batch = chunks.size
            val frameCounts = chunks.map { features.frameCount(it.size) }
            val maxFrames = frameCounts.maxOrNull() ?: 0
            require(maxFrames > 0) { "слишком короткие фрагменты для эмбеддинга" }

            val input = Array(batch) { index ->
                val perFrame = features.subtractMean(features.extract(chunks[index]))
                Array(maxFrames) { frame -> perFrame.getOrElse(frame) { FloatArray(80) } }
            }

            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(flatten(input, batch, maxFrames, WespeakerFeatures.MEL_BINS)),
                longArrayOf(batch.toLong(), maxFrames.toLong(), WespeakerFeatures.MEL_BINS.toLong()),
            ).use { tensor ->
                session.run(mapOf("feats" to tensor)).use { output ->
                    val embs = output.get("embs").get() as OnnxTensor
                    val values = embs.value as Array<FloatArray>
                    for (index in 0 until batch) {
                        val source = values[index]
                        var norm = 0.0
                        for (value in source) norm += value.toDouble() * value
                        val length = kotlin.math.sqrt(norm).coerceAtLeast(1e-9)
                        val target = embeddings[chunkRows[index]]
                        for (dimensionIndex in 0 until minOf(dimension, source.size)) {
                            target[dimensionIndex] = (source[dimensionIndex] / length).toFloat()
                        }
                    }
                }
            }
        }

        return EmbeddingResult(embeddings, valid, windowIndices, localSpeakers)
    }

    private fun flatten(
        input: Array<Array<FloatArray>>,
        batch: Int,
        frames: Int,
        bins: Int,
    ): FloatArray {
        val flat = FloatArray(batch * frames * bins)
        var position = 0
        for (index in 0 until batch) {
            for (frame in 0 until frames) {
                for (bin in 0 until bins) flat[position++] = input[index][frame][bin]
            }
        }
        return flat
    }

    override fun close() {
        session.close()
    }

    companion object {
        const val EMBEDDING_DIM = 256
    }
}
