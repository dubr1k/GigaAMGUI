package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource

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

    fun extract(samples: FloatArray, segmentation: SegmentationResult, progress: (Int, Int) -> Unit = { _, _ -> }): EmbeddingResult =
        extract(AudioClip(samples, sampleRate), segmentation, progress)

    fun extract(clip: PcmSource, segmentation: SegmentationResult, progress: (Int, Int) -> Unit = { _, _ -> }): EmbeddingResult {
        progress(0, 0)
        val windows = segmentation.windows
        val local = SpeakerSegmentation.LOCAL_SPEAKERS
        val rows = windows * local
        val valid = BooleanArray(rows)
        val windowIndices = IntArray(rows) { it / local }
        val localSpeakers = IntArray(rows) { it % local }
        val minSamples = maxOf(1, (minSpeechSeconds * sampleRate).toInt())
        val frameSamples = maxOf(1, Math.round(segmentation.frameStep * sampleRate).toInt())

        // Сначала считаем длины, чтобы сохранить такое же дополнение нулями,
        // как при одном вызове WeSpeaker на всю запись. Саму речь пока не копируем.
        val lengths = IntArray(rows)
        val chunkRows = ArrayList<Int>()
        for (row in 0 until rows) {
            val window = windowIndices[row]
            val speaker = localSpeakers[row]
            val frames = segmentation.probabilities[window]
            val start = (segmentation.windowStarts[window] * sampleRate).toInt()
            var speechFrames = 0
            for (frame in frames.indices) {
                if (frames[frame][speaker] >= threshold) {
                    speechFrames++
                    lengths[row] += (clip.sampleCount - start - frame * frameSamples).coerceIn(0, frameSamples)
                }
            }
            if (speechFrames * segmentation.frameStep < minSpeechSeconds || lengths[row] < minSamples) continue
            valid[row] = true
            chunkRows.add(row)
        }

        val dimension = EMBEDDING_DIM
        val embeddings = Array(rows) { FloatArray(dimension) }
        val maxFrames = chunkRows.maxOfOrNull { features.frameCount(lengths[it]) } ?: 0
        val bins = WespeakerFeatures.MEL_BINS
        val batches = chunkRows.chunked(BATCH_SIZE)
        progress(0, batches.size)
        for ((batchIndex, batchRows) in batches.withIndex()) {
            val batch = batchRows.size
            require(maxFrames > 0) { "слишком короткие фрагменты для эмбеддинга" }
            val input = FloatArray(batch * maxFrames * bins)
            for ((index, row) in batchRows.withIndex()) {
                val window = windowIndices[row]
                val speaker = localSpeakers[row]
                val frames = segmentation.probabilities[window]
                val start = (segmentation.windowStarts[window] * sampleRate).toInt()
                val available = minOf(frames.size * frameSamples, clip.sampleCount - start)
                val samples = clip.read(start, start + available)
                val picked = FloatArray(lengths[row])
                var offset = 0
                for (frame in frames.indices) {
                    val from = frame * frameSamples
                    if (from >= samples.size) break
                    if (frames[frame][speaker] >= threshold) {
                        val end = minOf(samples.size, from + frameSamples)
                        samples.copyInto(picked, offset, from, end)
                        offset += end - from
                    }
                }
                val perFrame = features.subtractMean(features.extract(picked))
                for (frame in perFrame.indices) {
                    perFrame[frame].copyInto(input, (index * maxFrames + frame) * bins)
                }
            }

            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(input),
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
                        val target = embeddings[batchRows[index]]
                        for (dimensionIndex in 0 until minOf(dimension, source.size)) {
                            target[dimensionIndex] = (source[dimensionIndex] / length).toFloat()
                        }
                    }
                }
            }
            progress(batchIndex + 1, batches.size)
        }

        return EmbeddingResult(embeddings, valid, windowIndices, localSpeakers)
    }

    override fun close() {
        session.close()
    }

    companion object {
        private const val BATCH_SIZE = 4
        const val EMBEDDING_DIM = 256
    }
}
