package dev.dubr1k.gigaam.core.diarization

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Признаки wespeaker сверяются с эталоном скрипта: кадры, каналы и значения.
 *
 * Это тот же kaldi-fbank, что в onnx-asr; расхождение в преэмфазе или
 * порядке мел-матрицы сдвигает эмбеддинги и меняет число спикеров.
 */
class WespeakerFeaturesTest {

    private val reference = Json.parseToJsonElement(
        readText("diarization/liquid_smoke_diarization.json"),
    ).jsonObject

    @Test
    fun frameCountFollowsSnipEdges() {
        val features = WespeakerFeatures()
        assertEquals(0, features.frameCount(399))
        assertEquals(1, features.frameCount(400))
        assertEquals(1 + (560 - 400) / 160, features.frameCount(560))
    }

    @Test
    fun matchesPythonReference() {
        val chunk = readFloats("diarization/liquid_smoke_chunk.f32")
        val expectedFrames = reference["feature_frames"]!!.jsonPrimitive.int
        val expectedBins = reference["feature_bins"]!!.jsonPrimitive.int
        val expected = readMatrix("diarization/liquid_smoke_features.f32", expectedFrames, expectedBins)

        val actual = WespeakerFeatures().extract(chunk)

        assertEquals("кадры", expectedFrames, actual.size)
        assertEquals("каналы", expectedBins, actual[0].size)

        var worst = 0.0
        var total = 0.0
        var count = 0
        for (frame in expected.indices) {
            for (bin in expected[frame].indices) {
                val difference = kotlin.math.abs(expected[frame][bin] - actual[frame][bin]).toDouble()
                if (difference > worst) worst = difference
                total += difference
                count++
            }
        }
        println("fbank: худшее расхождение $worst, среднее ${total / count}")
        assertTrue("расхождение $worst больше 1e-3", worst < 1e-3)
    }

    private fun readText(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes().decodeToString() }

    private fun readFloats(path: String): FloatArray {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }

    private fun readMatrix(path: String, frames: Int, bins: Int): Array<FloatArray> {
        val flat = readFloats(path)
        require(flat.size == frames * bins) { "$path: ${flat.size} значений вместо ${frames * bins}" }
        return Array(frames) { frame -> FloatArray(bins) { bin -> flat[frame * bins + bin] } }
    }
}
