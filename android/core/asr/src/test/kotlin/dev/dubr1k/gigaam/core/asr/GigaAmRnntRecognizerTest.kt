package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.media.WavDecoder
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
 * GigaAM v4 (RNN-T) против эталона, посчитанного теми же ONNX-файлами на
 * Python (`tools/generate_asr_reference.py --kind rnnt`).
 *
 * Весов в репозитории нет: тест идёт только при заданных `GIGAAM_V4_ENCODER`,
 * `GIGAAM_V4_ADVANCE` и `GIGAAM_V4_VOCAB`; иначе помечается пропущенным.
 */
class GigaAmRnntRecognizerTest {

    private val encoderPath: String = System.getProperty("gigaam.v4Encoder").orEmpty()
    private val advancePath: String = System.getProperty("gigaam.v4Advance").orEmpty()
    private val vocabPath: String = System.getProperty("gigaam.v4Vocab").orEmpty()

    private fun modelsPresent(): Boolean =
        encoderPath.isNotBlank() && File(encoderPath).isFile &&
            advancePath.isNotBlank() && File(advancePath).isFile &&
            vocabPath.isNotBlank() && File(vocabPath).isFile

    @Test
    fun matchesReferenceTokensAndText() {
        assumeTrue("модели v4 не заданы: GIGAAM_V4_ENCODER, GIGAAM_V4_ADVANCE, GIGAAM_V4_VOCAB", modelsPresent())

        val reference = Json.parseToJsonElement(readText("asr/liquid_smoke_v4_rnnt.json")).jsonObject
        val features = readFeatures("asr/liquid_smoke_v4_features.f32", reference["mel_bins"]!!.jsonPrimitive.int)
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())

        val expectedTokens = reference["tokens"]!!.jsonArray.map { it.jsonPrimitive.int }
        val expectedText = reference["text"]!!.jsonPrimitive.content

        GigaAmRnntRecognizer(encoderPath, advancePath, vocabulary).use { recognizer ->
            val result = recognizer.recognize(features)

            assertEquals("число кадров на входе", reference["frames"]!!.jsonPrimitive.int, result.inputFrames)
            assertEquals(
                "число кадров на выходе энкодера",
                reference["encoded_frames"]!!.jsonPrimitive.int,
                result.outputFrames,
            )
            println("v4: токенов ${result.tokens.size}, текст: ${result.text}")
            assertEquals("токены", expectedTokens, result.tokens.toList())
            assertEquals("текст", expectedText, result.text)
        }
    }

    @Test
    fun transcribesWavThroughPipeline() {
        assumeTrue("модели v4 не заданы", modelsPresent())

        val reference = Json.parseToJsonElement(readText("asr/liquid_smoke_v4_rnnt.json")).jsonObject
        val expectedText = reference["text"]!!.jsonPrimitive.content

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("asr/liquid_smoke.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())

        GigaAmRnntRecognizer(encoderPath, advancePath, vocabulary).use { recognizer ->
            val transcript = TranscriptionPipeline(recognizer).transcribe(clip)

            assertEquals(1, transcript.segments.size)
            assertEquals(expectedText, transcript.text)
            println("v4 сквозной прогон: ${transcript.text}")
        }
    }

    @Test
    fun alignsRussianWavWithoutChangingV4Text() {
        val ctc = File(System.getProperty("gigaam.ctcModel").orEmpty())
        val vocab = File(System.getProperty("gigaam.ctcVocab").orEmpty())
        val wav = File(System.getProperty("gigaam.v3RnntExample").orEmpty())
        assumeTrue("нужны v4, v3 CTC и example.wav", modelsPresent() && ctc.isFile && vocab.isFile && wav.isFile)
        val clip = WavDecoder().decode(wav.readBytes())
        val vocabulary = Vocabulary.parse(File(vocabPath).readText())
        GigaAmRnntRecognizer(encoderPath, advancePath, vocabulary).use { recognizer ->
            val original = TranscriptionPipeline(recognizer).transcribe(clip)
            CtcWordAligner(ctc.path, Vocabulary.parse(vocab.readText())).use { aligner ->
                val result = TranscriptionPipeline(recognizer, aligner = aligner).transcribe(clip)
                assertEquals(original.text, result.text)
                val segment = result.segments.single()
                val words = segment.words
                println("v4 + CTC: ${words.size} меток, текст: ${segment.text}")
                assertEquals(true, words.isNotEmpty())
                for (word in words) {
                    assertEquals(WordOrigin.ALIGNED, word.origin)
                    assertEquals(true, segment.text.substring(word.fromUtf16, word.toUtf16).isNotBlank())
                    assertEquals(true, word.startMs >= 0 && word.endMs > word.startMs && word.endMs <= result.durationSeconds * 1000 + 1)
                }
                assertEquals(true, words.zipWithNext().all { (a, b) -> a.toUtf16 <= b.fromUtf16 && a.endMs <= b.startMs })
            }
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
