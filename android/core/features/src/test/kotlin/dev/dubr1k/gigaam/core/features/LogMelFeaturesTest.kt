package dev.dubr1k.gigaam.core.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ln

/**
 * Сверка признаков с эталоном, посчитанным настоящим `torchaudio` по параметрам
 * GigaAM. Эталон лежит в `src/test/resources/fbank` и пересобирается скриптом
 * `tools/generate_fbank_reference.py`.
 */
class LogMelFeaturesTest {

    // Эталон посчитан torch в float32, наша реализация считает БПФ в double.
    // В значимых каналах это даёт расхождение порядка 1e-4…1e-3 в лог-домене
    // (доли процента энергии), а в каналах у самого пола clamp логарифм
    // усиливает шум округления до десятых. Поэтому критерий двухуровневый:
    // значимые каналы сверяются строго, каналы на полу — только на разумность.
    // 2e-3 в лог-домене — это десятые доли процента энергии: порядок суммирования
    // и FMA на другом устройстве не должны валить тест.
    private val tolerance = 2e-3f
    private val significantFloor = ln(1e-6).toFloat()
    private val floorTolerance = 0.05f

    @Test
    fun matchesPythonReferenceForAllCases() {
        val manifest = readText("fbank/manifest.json")
        val cases = parseCases(manifest)
        assertTrue("в manifest.json нет ни одного случая", cases.isNotEmpty())

        val extractor = LogMelFeatures()
        for (case in cases) {
            val samples = readFloatArray("fbank/${case.name}.in.f32")
            val expected = readFloatArray("fbank/${case.name}.mel.f32")

            assertEquals("${case.name}: число сэмплов", case.samples, samples.size)
            assertEquals("${case.name}: размер эталона", case.frames * case.melBins, expected.size)

            val actual = extractor.extract(samples)
            assertEquals("${case.name}: число кадров", case.frames, actual.size)

            var maxDiff = 0f
            var maxDiffAtFloor = 0f
            var significantCells = 0
            for (frame in 0 until case.frames) {
                assertEquals("${case.name}: мел-каналов в кадре $frame", case.melBins, actual[frame].size)
                for (mel in 0 until case.melBins) {
                    val reference = expected[frame * case.melBins + mel]
                    val diff = abs(actual[frame][mel] - reference)
                    if (reference > significantFloor) {
                        significantCells++
                        if (diff > maxDiff) maxDiff = diff
                    } else if (diff > maxDiffAtFloor) {
                        maxDiffAtFloor = diff
                    }
                }
            }

            println(
                "${case.name}: кадров ${case.frames}, значимых ячеек $significantCells, " +
                    "максимальное расхождение $maxDiff, на полу $maxDiffAtFloor",
            )
            if (significantCells > 0) {
                assertTrue(
                    "${case.name}: расхождение $maxDiff больше допуска $tolerance",
                    maxDiff <= tolerance,
                )
            }
            assertTrue(
                "${case.name}: на полу логарифма расхождение $maxDiffAtFloor больше $floorTolerance",
                maxDiffAtFloor <= floorTolerance,
            )
        }
    }

    @Test
    fun silenceGivesLogOfClampFloor() {
        val silent = FloatArray(LogMelFeatures.SAMPLE_RATE)
        val frames = LogMelFeatures().extract(silent)
        assertEquals(99, frames.size)
        val floor = ln(1e-9).toFloat()
        frames.forEach { frame ->
            frame.forEach { value ->
                assertEquals(floor, value, 1e-5f)
            }
        }
    }

    @Test
    fun tooShortAudioGivesNoFrames() {
        assertEquals(0, LogMelFeatures().frameCount(319))
        assertEquals(1, LogMelFeatures().frameCount(320))
        assertEquals(2, LogMelFeatures().frameCount(480))
    }

    private fun readText(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes().decodeToString() }

    private fun readFloatArray(path: String): FloatArray {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }
        require(bytes.size % 4 == 0) { "$path: размер не кратен 4" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }

    private data class ReferenceCase(
        val name: String,
        val samples: Int,
        val frames: Int,
        val melBins: Int,
    )

    /** Достаточно простого разбора: manifest.json пишет наш же скрипт. */
    private fun parseCases(json: String): List<ReferenceCase> {
        val blocks = Regex("\"([A-Za-z0-9_]+)\"\\s*:\\s*\\{([^}]*)}").findAll(json)
        return blocks.mapNotNull { match ->
            val name = match.groupValues[1]
            val body = match.groupValues[2]
            // Верхний уровень manifest.json тоже называется "cases" и содержит
            // вложенные блоки — его пропускаем по имени.
            if (name == "cases") return@mapNotNull null
            if (!body.contains("mel_bins")) return@mapNotNull null
            ReferenceCase(
                name = name,
                samples = intField(body, "samples") ?: return@mapNotNull null,
                frames = intField(body, "frames") ?: return@mapNotNull null,
                melBins = intField(body, "mel_bins") ?: return@mapNotNull null,
            )
        }.toList()
    }

    private fun intField(body: String, key: String): Int? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()
}
