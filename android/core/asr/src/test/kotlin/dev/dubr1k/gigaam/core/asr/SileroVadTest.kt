package dev.dubr1k.gigaam.core.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Сверка Silero VAD с эталоном, посчитанным onnx-asr (см.
 * `tools/generate_vad_reference.py`): вероятности по кадрам, сегменты в
 * сэмплах и итоговые регионы после слияния.
 *
 * Весов в репозитории нет. Тест выполняется, только если задан путь к модели:
 * `GIGAAM_VAD_MODEL=/path/to/silero_vad_16k_op15.onnx ./gradlew :core:asr:test`.
 * Без модели он помечается пропущенным, а не зелёным.
 */
class SileroVadTest {

    private val modelPath: String = System.getProperty("gigaam.vadModel").orEmpty()

    @Test
    fun matchesReferenceForSingleUtterance() {
        verify("single")
    }

    @Test
    fun matchesReferenceWithPauses() {
        verify("gaps")
    }

    private fun verify(name: String) {
        assumeTrue(
            "модель VAD не задана: экспортируйте GIGAAM_VAD_MODEL",
            modelPath.isNotBlank() && File(modelPath).isFile,
        )

        val input = readFloats("vad/${name}_input.f32")
        val reference = Json.parseToJsonElement(readText("vad/${name}_reference.json")).jsonObject
        val expectedProbabilities = reference["probabilities"]!!.jsonArray.map { it.jsonPrimitive.content.toFloat() }
        val expectedSegments = longPairs(reference["segments"]!!.jsonArray.map { it.jsonArray })
        val expectedRegions = doublePairs(reference["regions"]!!.jsonArray.map { it.jsonArray })

        SileroVad(modelPath).use { vad ->
            val probabilities = vad.speechProbabilities(input, VadSegmentation.SAMPLE_RATE)

            assertEquals("$name: число кадров", expectedProbabilities.size, probabilities.size)
            var maxProbabilityDiff = 0f
            for (index in expectedProbabilities.indices) {
                val diff = abs(expectedProbabilities[index] - probabilities[index])
                if (diff > maxProbabilityDiff) maxProbabilityDiff = diff
            }
            println("$name: кадров ${probabilities.size}, расхождение вероятностей $maxProbabilityDiff")
            assertTrue("$name: вероятности расходятся на $maxProbabilityDiff", maxProbabilityDiff <= 1e-4f)

            val segments = VadSegmentation
                .findSegments(probabilities)
                .map { it.startSample to it.endSample }
            assertEquals("$name: сегменты", expectedSegments, segments)

            val regions = SpeechRegionMerger.merge(
                VadSegmentation.speechRegions(probabilities, waveformLength = input.size.toLong()),
                audioDuration = input.size.toDouble() / VadSegmentation.SAMPLE_RATE,
            )
            assertEquals("$name: число регионов", expectedRegions.size, regions.size)
            for (index in regions.indices) {
                assertEquals(
                    "$name: начало региона $index",
                    expectedRegions[index].first,
                    regions[index].startSeconds,
                    1e-6,
                )
                assertEquals(
                    "$name: конец региона $index",
                    expectedRegions[index].second,
                    regions[index].endSeconds,
                    1e-6,
                )
            }
        }
    }

    private fun longPairs(arrays: List<kotlinx.serialization.json.JsonArray>): List<Pair<Long, Long>> =
        arrays.map { it[0].jsonPrimitive.content.toLong() to it[1].jsonPrimitive.content.toLong() }

    private fun doublePairs(arrays: List<kotlinx.serialization.json.JsonArray>): List<Pair<Double, Double>> =
        arrays.map { it[0].jsonPrimitive.content.toDouble() to it[1].jsonPrimitive.content.toDouble() }

    private fun readText(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes().decodeToString() }

    private fun readFloats(path: String): FloatArray {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }
}
