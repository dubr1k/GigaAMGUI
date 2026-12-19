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
 * GigaAM Multilingual v2 (RNN-T, 776M) против эталона из того же экспорта.
 *
 * Особенность модели: энкодер ждёт one-hot вектор языка из 32 значений
 * (слот 0 — автоопределение), а граф отдаёт две головы, из которых
 * пунктированная — нулевая. Тест это фиксирует, иначе легко получить
 * «сырой» текст без пунктуации и с мусором из второй головы.
 *
 * Нужны `GIGAAM_MLV2_ENCODER`, `GIGAAM_MLV2_ADVANCE`, `GIGAAM_MLV2_VOCAB`.
 */
class MultilingualV2RnntRecognizerTest {

    private val encoderPath: String = System.getProperty("gigaam.mlv2Encoder").orEmpty()
    private val advancePath: String = System.getProperty("gigaam.mlv2Advance").orEmpty()
    private val vocabPath: String = System.getProperty("gigaam.mlv2Vocab").orEmpty()

    private fun modelsPresent(): Boolean =
        encoderPath.isNotBlank() && File(encoderPath).isFile &&
            advancePath.isNotBlank() && File(advancePath).isFile &&
            vocabPath.isNotBlank() && File(vocabPath).isFile

    @Test
    fun matchesReferenceTokensAndText() {
        assumeTrue(
            "модель multilingual v2 не задана: GIGAAM_MLV2_ENCODER, GIGAAM_MLV2_ADVANCE, GIGAAM_MLV2_VOCAB",
            modelsPresent(),
        )

        val reference = Json.parseToJsonElement(readText("asr/liquid_smoke_mlv2_rnnt.json")).jsonObject
        val features = readFeatures("asr/liquid_smoke_mlv2_features.f32", reference["mel_bins"]!!.jsonPrimitive.int)
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())

        val expectedTokens = reference["tokens"]!!.jsonArray.map { it.jsonPrimitive.int }
        val expectedText = reference["text"]!!.jsonPrimitive.content

        GigaAmRnntRecognizer(
            encoderPath = encoderPath,
            advancePath = advancePath,
            vocabulary = vocabulary,
            languageSlots = 32,
            languageSlot = 0,
        ).use { recognizer ->
            val result = recognizer.recognize(features)

            println("multilingual v2: токенов ${result.tokens.size}, слов ${result.words.size}, текст: ${result.text}")
            assertEquals("кадры на входе", reference["frames"]!!.jsonPrimitive.int, result.inputFrames)
            assertEquals("токены", expectedTokens, result.tokens.toList())
            assertEquals("текст", expectedText, result.text)
            assertEquals("пунктуация сохранена", true, result.text.endsWith("."))
            assertEquals("кадры токенов извлечены из второго выхода advance", result.tokens.size, result.tokenStartFrames?.size)
            assertEquals("слова с метками собраны", true, result.words.isNotEmpty())
            assertEquals(
                "слова монотонны и не выходят за текст",
                true,
                result.words.all { it.endMs > it.startMs && it.fromUtf16 in 0 until it.toUtf16 && it.toUtf16 <= result.text.length },
            )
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
