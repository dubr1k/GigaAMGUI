package dev.dubr1k.gigaam.core.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GigaAM Multilingual CTC (220M): та же архитектура выхода, что у v3, но
 * словарь из 71 символа и blank — последний индекс (70), а не 256.
 *
 * Тест идёт только при заданных `GIGAAM_ML_MODEL` и `GIGAAM_ML_VOCAB`.
 */
class MultilingualCtcRecognizerTest {

    private val modelPath: String = System.getProperty("gigaam.mlModel").orEmpty()
    private val vocabPath: String = System.getProperty("gigaam.mlVocab").orEmpty()

    private fun modelsPresent(): Boolean =
        modelPath.isNotBlank() && File(modelPath).isFile && vocabPath.isNotBlank() && File(vocabPath).isFile

    @Test
    fun matchesReferenceTokensAndText() {
        assumeTrue("модель multilingual не задана: GIGAAM_ML_MODEL, GIGAAM_ML_VOCAB", modelsPresent())

        val reference = Json.parseToJsonElement(readText(int8Reference("asr/liquid_smoke_ml_ctc.json"))).jsonObject
        val features = readFeatures("asr/liquid_smoke_ml_features.f32", reference["mel_bins"]!!.jsonPrimitive.int)
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())

        assertEquals("blank-токен — последний в словаре", vocabulary.size - 1, vocabulary.blankIndex)
        val expectedTokens = reference["tokens"]!!.jsonArray.map { it.jsonPrimitive.int }
        val expectedText = reference["text"]!!.jsonPrimitive.content

        GigaAmCtcRecognizer(modelPath, vocabulary).use { recognizer ->
            val result = recognizer.recognize(features)

            println("multilingual: токенов ${result.tokens.size}, текст: ${result.text}")
            assertEquals("токены", expectedTokens, result.tokens.toList())
            assertEquals("текст", expectedText, result.text)
            assertEquals(true, result.words.isNotEmpty())
            assertEquals(true, result.words.all { result.text.substring(it.fromUtf16, it.toUtf16).isNotBlank() && it.endMs > it.startMs })
            assertEquals(reference["frames"]!!.jsonPrimitive.int, result.inputFrames)
        }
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
