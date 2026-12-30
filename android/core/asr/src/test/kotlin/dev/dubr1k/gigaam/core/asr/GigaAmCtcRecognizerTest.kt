package dev.dubr1k.gigaam.core.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import dev.dubr1k.gigaam.core.media.WavDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Сверка распознавания с эталоном, посчитанным тем же INT8-экспортом на
 * Python (`tools/generate_asr_reference.py`).
 *
 * Весов в репозитории нет: тест выполняется, только если заданы
 * `GIGAAM_CTC_MODEL` (файл `v3_e2e_ctc.int8.onnx`) и `GIGAAM_CTC_VOCAB`
 * (файл `v3_e2e_ctc_vocab.txt`).
 */
class GigaAmCtcRecognizerTest {

    private val modelPath: String = System.getProperty("gigaam.ctcModel").orEmpty()
    private val vocabPath: String = System.getProperty("gigaam.ctcVocab").orEmpty()

    @Test
    fun recognizesReferenceWindow() {
        assumeTrue(
            "модель CTC не задана: экспортируйте GIGAAM_CTC_MODEL и GIGAAM_CTC_VOCAB",
            modelPath.isNotBlank() && File(modelPath).isFile &&
                vocabPath.isNotBlank() && File(vocabPath).isFile,
        )

        val reference = Json.parseToJsonElement(readText("asr/liquid_smoke_ctc.json")).jsonObject
        val features = readFeatures("asr/liquid_smoke_features.f32", reference["mel_bins"]!!.jsonPrimitive.int)

        val vocabulary = Vocabulary.parse(File(vocabPath).readText())
        val expectedTokens = reference["tokens"]!!.jsonArray.map { it.jsonPrimitive.int }
        val expectedText = reference["text"]!!.jsonPrimitive.content
        val libraryText = reference["text_onnx_asr"]!!.jsonPrimitive.content

        GigaAmCtcRecognizer(modelPath, vocabulary).use { recognizer ->
            val result = recognizer.recognize(features)

            assertEquals(
                "число кадров на входе",
                reference["frames"]!!.jsonPrimitive.int,
                result.inputFrames,
            )
            assertEquals(
                "число кадров на выходе энкодера",
                reference["log_prob_frames"]!!.jsonPrimitive.int,
                result.outputFrames,
            )
            println("токенов: ${result.tokens.size}, текст: ${result.text}")
            assertEquals("токены", expectedTokens, result.tokens.toList())
            assertEquals("текст", expectedText, result.text)
            assertTrue(result.words.isNotEmpty())
            assertTrue(result.words.all { result.text.substring(it.fromUtf16, it.toUtf16).isNotBlank() && it.endMs > it.startMs })

            // Библиотека onnx-asr считает признаки в float32 и на один
            // пограничный токен расходится с нашим double-путём: сверяем текст
            // без учёта пробелов и требуем CER не выше 2 %.
            assertEquals(
                "текст против onnx-asr (без пробелов)",
                normalize(libraryText),
                normalize(result.text),
            )
            assertTrue("CER ${cer(libraryText, result.text)} выше 2 %", cer(libraryText, result.text) <= 0.02)
        }
    }

    /**
     * Сквозная проверка связки: WAV → признаки → VAD-пайплайн → текст.
     * VAD здесь не подключён, поэтому файл идёт одним окном, как в эталоне.
     */
    @Test
    fun transcribesWavEndToEnd() {
        assumeTrue(
            "модель CTC не задана",
            modelPath.isNotBlank() && File(modelPath).isFile &&
                vocabPath.isNotBlank() && File(vocabPath).isFile,
        )

        val reference = Json.parseToJsonElement(readText("asr/liquid_smoke_ctc.json")).jsonObject
        val expectedText = reference["text"]!!.jsonPrimitive.content

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("asr/liquid_smoke.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())

        GigaAmCtcRecognizer(modelPath, vocabulary).use { recognizer ->
            val pipeline = TranscriptionPipeline(recognizer)
            val transcript = pipeline.transcribe(clip)

            assertEquals(1, transcript.segments.size)
            assertEquals(expectedText, transcript.text)
            assertEquals(clip.samples.size.toDouble() / clip.sampleRate, transcript.durationSeconds, 1e-6)
            println("сквозной прогон: ${transcript.text}")
        }
    }

    @Test
    fun recognizesV4CtcWithCharacterVocabulary() {
        val path = System.getProperty("gigaam.v4CtcDir").orEmpty()
        assumeTrue(path.isNotBlank())
        val vocabulary = Vocabulary.parse(File(path, "gigaam_ctc_vocab.txt").readText())
        assertEquals(145, vocabulary.blankIndex)
        val features = readFeatures("asr/liquid_smoke_features.f32", 64)
        GigaAmCtcRecognizer(File(path, "gigaam_ctc_q.onnx").absolutePath, vocabulary).use {
            val result = it.recognize(features)
            assertEquals(98, result.outputFrames)
            assertTrue(result.words.size >= 4)
            assertTrue(result.words.all { word -> word.endMs > word.startMs && word.endMs <= 3920 })
            println("v4 CTC: ${result.text}")
        }
    }

    private fun normalize(text: String): String = text.filterNot { it.isWhitespace() }

    private fun cer(reference: String, hypothesis: String): Double {
        val expected = normalize(reference)
        val actual = normalize(hypothesis)
        if (expected.isEmpty()) return if (actual.isEmpty()) 0.0 else 1.0
        val previous = IntArray(expected.length + 1) { it }
        val current = IntArray(expected.length + 1)
        for (index in 1..actual.length) {
            current[0] = index
            for (expectedIndex in 1..expected.length) {
                val substitution = previous[expectedIndex - 1] +
                    if (actual[index - 1] == expected[expectedIndex - 1]) 0 else 1
                current[expectedIndex] = minOf(
                    previous[expectedIndex] + 1,
                    current[expectedIndex - 1] + 1,
                    substitution,
                )
            }
            current.copyInto(previous)
        }
        return previous[expected.length].toDouble() / expected.length
    }

    private fun readText(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes().decodeToString() }

    private fun readFeatures(path: String, melBins: Int): Array<FloatArray> {
        val bytes = checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }
        require(bytes.size % (4 * melBins) == 0) { "$path: размер не кратен строке из $melBins значений" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val frames = bytes.size / (4 * melBins)
        return Array(frames) { FloatArray(melBins) { buffer.float } }
    }
}
