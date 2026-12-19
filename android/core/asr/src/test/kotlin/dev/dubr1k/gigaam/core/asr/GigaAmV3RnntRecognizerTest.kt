package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.features.LogMelFeatures
import dev.dubr1k.gigaam.core.media.WavDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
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

/**
 * GigaAM v3 (e2e RNN-T, три INT8-графа) против эталона из того же экспорта.
 *
 * Весов в репозитории нет: тест идёт только при заданных
 * `GIGAAM_V3_RNNT_ENCODER`, `GIGAAM_V3_RNNT_DECODER`, `GIGAAM_V3_RNNT_JOINT`
 * и `GIGAAM_V3_RNNT_VOCAB` (файлы `v3_e2e_rnnt_*` из
 * `istupakov/gigaam-v3-onnx`), иначе помечается пропущенным.
 *
 * Две независимые сверки: токены Python ONNX Runtime на зафиксированных
 * признаках и полный русский WAV с эталоном GigaAM и onnx-asr.
 */
class GigaAmV3RnntRecognizerTest {

    private val encoderPath: String = System.getProperty("gigaam.v3RnntEncoder").orEmpty()
    private val decoderPath: String = System.getProperty("gigaam.v3RnntDecoder").orEmpty()
    private val jointPath: String = System.getProperty("gigaam.v3RnntJoint").orEmpty()
    private val vocabPath: String = System.getProperty("gigaam.v3RnntVocab").orEmpty()

    private fun modelsPresent(): Boolean =
        encoderPath.isNotBlank() && File(encoderPath).isFile &&
            decoderPath.isNotBlank() && File(decoderPath).isFile &&
            jointPath.isNotBlank() && File(jointPath).isFile &&
            vocabPath.isNotBlank() && File(vocabPath).isFile

    @Test
    fun matchesReferenceTokensAndText() {
        assumeTrue(
            "модель v3 rnnt не задана: GIGAAM_V3_RNNT_ENCODER, GIGAAM_V3_RNNT_DECODER, " +
                "GIGAAM_V3_RNNT_JOINT, GIGAAM_V3_RNNT_VOCAB",
            modelsPresent(),
        )

        val reference = Json.parseToJsonElement(readText(int8Reference(REFERENCE))).jsonObject
        val features = readFeatures(FEATURES, reference["mel_bins"]!!.jsonPrimitive.int)
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())

        val expectedTokens = reference["tokens"]!!.jsonArray.map { it.jsonPrimitive.int }
        val expectedText = reference["text"]!!.jsonPrimitive.content

        recognizer(vocabulary).use { recognizer ->
            val result = recognizer.recognize(features)

            assertEquals("кадры на входе", reference["frames"]!!.jsonPrimitive.int, result.inputFrames)
            assertEquals(
                "кадры на выходе энкодера",
                reference["encoded_frames"]!!.jsonPrimitive.int,
                result.outputFrames,
            )
            println("v3 rnnt: токенов ${result.tokens.size}, текст: ${result.text}")
            assertEquals("токены", expectedTokens, result.tokens.toList())
            assertEquals("текст", expectedText, result.text)
            assertTrue(result.words.isNotEmpty())
            assertTrue(result.words.all { result.text.substring(it.fromUtf16, it.toUtf16).isNotBlank() && it.endMs > it.startMs })
        }
    }

    /**
     * Сквозная проверка: WAV → `LogMelFeatures` → RNN-T → текст. Ловит
     * расхождение фронтенда: признаки считаются здесь, а не берутся готовыми.
     */
    @Test
    fun transcribesWavEndToEnd() {
        assumeTrue("модель v3 rnnt не задана", modelsPresent())

        val wav = File(System.getProperty("gigaam.v3RnntExample").orEmpty())
        assumeTrue("нужен официальный GigaAM example.wav", wav.isFile)
        val clip = WavDecoder().decode(wav.readBytes())

        recognizer(Vocabulary.parse(File(vocabPath).readText())).use { recognizer ->
            val text = TranscriptionPipeline(recognizer).transcribe(clip).text
            println("v3 RNN-T, русский WAV: $text")
            assertEquals(
                "Ничьих не требуя похвал, Счастлив уж я надеждой сладкой, Что дева с трепетом любви " +
                    "Посмотрит, может быть, украдкой На песни грешные мои. У лукоморья дуб зелёный.",
                text,
            )
        }
    }

    /**
     * Длинный клип (17,5 с): проверяем длину последовательности и речь в нескольких окнах энкодера.
     */
    @Test
    fun transcribesLongClip() {
        assumeTrue("модель v3 rnnt не задана", modelsPresent())

        val features = LogMelFeatures().extract(readSamples(LONG_WAV))

        recognizer(Vocabulary.parse(File(vocabPath).readText())).use { recognizer ->
            val result = recognizer.recognize(features)
            println("v3 rnnt длинный клип: ${result.tokens.size} токенов, ${result.text}")

            assertEquals("кадры на входе", 1754, result.inputFrames)
            assertEquals("кадры на выходе энкодера", 439, result.outputFrames)
            assertTrue("пустой текст распознавания", result.tokens.isNotEmpty())
            assertTrue("речь не распознана: '${result.text}'", result.text.contains("оффлайн"))
            assertTrue("речь не распознана: '${result.text}'", result.text.contains("клин машин"))
        }
    }

    private fun recognizer(vocabulary: Vocabulary): GigaAmV3RnntRecognizer =
        GigaAmV3RnntRecognizer(encoderPath, decoderPath, jointPath, vocabulary)

    private fun readSamples(resource: String): FloatArray = WavDecoder().decode(
        checkNotNull(javaClass.classLoader?.getResourceAsStream(resource)) { "нет ресурса $resource" }
            .use { it.readBytes() },
    ).samples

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

    private companion object {
        const val REFERENCE = "asr/liquid_smoke_v3_rnnt.json"
        const val FEATURES = "asr/liquid_smoke_features.f32"
        const val LONG_WAV = "asr/two_speakers.wav"
    }
}
