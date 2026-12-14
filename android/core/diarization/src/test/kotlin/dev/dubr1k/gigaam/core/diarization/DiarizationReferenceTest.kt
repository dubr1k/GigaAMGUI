package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.media.WavDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Диаризация против эталона, посчитанного тем же ONNX-путём на Python
 * (`tools/generate_diarization_reference.py`).
 *
 * Сравниваются три уровня: вероятности сегментации, эмбеддинги и метки
 * кластеров. Порознь они бесполезны: сегментация может совпасть, а
 * кластеризация — развалить спикеров, и наоборот.
 *
 * Весов в репозитории нет: нужны `GIGAAM_SEG_MODEL` и `GIGAAM_EMB_MODEL`.
 */
class DiarizationReferenceTest {

    private val segPath: String = System.getProperty("gigaam.segModel").orEmpty()
    private val embPath: String = System.getProperty("gigaam.embModel").orEmpty()

    private fun modelsPresent(): Boolean =
        segPath.isNotBlank() && File(segPath).isFile && embPath.isNotBlank() && File(embPath).isFile

    @Test
    fun segmentationMatchesReference() {
        assumeTrue("модели диаризации не заданы: GIGAAM_SEG_MODEL", modelsPresent())

        val reference = reference("liquid_smoke")
        val samples = readWav("asr/liquid_smoke.wav")

        SpeakerSegmentation(segPath).use { segmentation ->
            val result = segmentation.segment(samples)

            assertEquals("окон", reference["windows"]!!.jsonPrimitive.int, result.windows)
            assertEquals("кадров", reference["frames"]!!.jsonPrimitive.int, result.frames)
            assertEquals(
                "шаг кадра",
                reference["frame_step"]!!.jsonPrimitive.content.toDouble(),
                result.frameStep,
                1e-12,
            )

            val expected = readMatrix(
                "diarization/liquid_smoke_segmentation.f32",
                result.windows * result.frames,
                SpeakerSegmentation.LOCAL_SPEAKERS,
            )
            var worst = 0.0
            for (window in 0 until result.windows) {
                for (frame in 0 until result.frames) {
                    for (speaker in 0 until SpeakerSegmentation.LOCAL_SPEAKERS) {
                        val difference = kotlin.math.abs(
                            expected[window * result.frames + frame][speaker] -
                                result.probabilities[window][frame][speaker],
                        ).toDouble()
                        if (difference > worst) worst = difference
                    }
                }
            }
            println("сегментация: худшее расхождение $worst")
            assertTrue("расхождение вероятностей $worst больше 1e-4", worst < 1e-4)
        }
    }

    @Test
    fun partialBatchPreservesPaddingAndRowMapping() {
        assumeTrue(modelsPresent())
        val samples = readWav("asr/liquid_smoke.wav")
        val frames = Array(100) { i -> floatArrayOf(1f, if (i < 50) 1f else 0f, 0f) }
        val segmentation = SegmentationResult(
            // Последняя неполная партия содержит только короткий фрагмент.
            probabilities = arrayOf(frames, frames, Array(100) { i ->
                floatArrayOf(0f, if (i < 50) 1f else 0f, 0f)
            }),
            windowStarts = DoubleArray(3),
            frameStep = 0.02,
            audioDuration = samples.size / 16000.0,
        )
        SpeakerEmbeddings(embPath).use { engine ->
            val result = engine.extract(samples, segmentation)
            assertEquals(listOf(0, 1, 3, 4, 7), result.valid.indices.filter { result.valid[it] })
            org.junit.Assert.assertArrayEquals(result.embeddings[1], result.embeddings[7], 1e-4f)
        }
    }

    @Test
    fun embeddingsMatchReference() {
        assumeTrue("модели диаризации не заданы: GIGAAM_EMB_MODEL", modelsPresent())

        val reference = reference("liquid_smoke")
        val samples = readWav("asr/liquid_smoke.wav")

        SpeakerSegmentation(segPath).use { segmentation ->
            val segmentationResult = segmentation.segment(samples)
            SpeakerEmbeddings(embPath).use { embeddings ->
                val result = embeddings.extract(samples, segmentationResult)

                val rows = reference["valid_rows"]!!
                val validRows = rows.toString().trim('[', ']').split(",")
                    .mapNotNull { it.trim().toIntOrNull() }
                assertEquals("валидные строки", validRows, result.valid.indices.filter { result.valid[it] })

                val dimension = reference["embedding_dim"]!!.jsonPrimitive.int
                val expected = readMatrix("diarization/liquid_smoke_embeddings.f32", result.valid.size, dimension)

                for (row in validRows) {
                    var dot = 0.0
                    var left = 0.0
                    var right = 0.0
                    for (index in 0 until dimension) {
                        dot += expected[row][index].toDouble() * result.embeddings[row][index]
                        left += expected[row][index].toDouble() * expected[row][index]
                        right += result.embeddings[row][index].toDouble() * result.embeddings[row][index]
                    }
                    val cosine = dot / (kotlin.math.sqrt(left) * kotlin.math.sqrt(right))
                    println("эмбеддинг строки $row: косинус $cosine")
                    assertTrue("косинус $cosine меньше 0.999", cosine > 0.999)
                }
            }
        }
    }

    @Test
    fun clusterLabelsMatchReference() {
        assumeTrue("модели диаризации не заданы", modelsPresent())

        val reference = reference("liquid_smoke")
        val samples = readWav("asr/liquid_smoke.wav")

        SpeakerSegmentation(segPath).use { segmentation ->
            val segmentationResult = segmentation.segment(samples)
            SpeakerEmbeddings(embPath).use { embeddings ->
                val result = embeddings.extract(samples, segmentationResult)
                val labels = SpeakerClusterer(threshold = 0.6f).cluster(result)

                val expected = reference["labels"].toString().trim('[', ']').split(",")
                    .mapNotNull { it.trim().toIntOrNull() }
                assertEquals("метки кластеров", expected, labels.toList())
            }
        }
    }

    @Test
    fun turnsMatchReferenceOnSingleVoice() {
        assumeTrue("модели диаризации не заданы", modelsPresent())

        val reference = reference("liquid_smoke")
        val samples = readWav("asr/liquid_smoke.wav")

        Diarizer(segPath, embPath).use { diarizer ->
            val events = mutableListOf<SpeakerProgress>()
            val turns = diarizer.diarize(samples) { events.add(it) }
            assertEquals(SpeakerStage.entries.drop(1), events.map { it.stage }.distinct())
            for (stage in listOf(SpeakerStage.SEGMENTATION, SpeakerStage.EMBEDDINGS)) {
                val steps = events.filter { it.stage == stage && it.total > 0 }
                assertEquals((0..steps.last().total).toList(), steps.map { it.completed })
            }

            assertTrue("должен быть хотя бы один отрезок", turns.isNotEmpty())
            assertEquals("спикеров", 1, turns.map { it.speaker }.distinct().size)
            println("отрезки: ${turns.map { "%.2f–%.2f/%d".format(it.startSeconds, it.endSeconds, it.speaker) }}")
            assertEquals("начало первого отрезка", 0.0, turns.first().startSeconds, 0.05)
            val expectedTurns = reference["turns"].toString()
            println("эталонные отрезки: $expectedTurns")
            assertTrue("речь должна закончиться около 3.7 с", turns.first().endSeconds in 3.4..4.1)
        }
    }

    private fun reference(name: String): kotlinx.serialization.json.JsonObject =
        Json.parseToJsonElement(readText("diarization/${name}_diarization.json")).jsonObject

    private fun readText(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes().decodeToString() }

    private fun readWav(resource: String): FloatArray {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(resource)) { "нет $resource" }
            .use { it.readBytes() }
        return WavDecoder().decode(bytes).samples
    }

    private fun readMatrix(path: String, rows: Int, columns: Int): Array<FloatArray> {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }
        require(bytes.size >= rows * columns * 4) {
            "$path: ${bytes.size} байт вместо ${rows * columns * 4}"
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return Array(rows) { FloatArray(columns) { buffer.float } }
    }
}
