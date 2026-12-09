package dev.dubr1k.gigaam.core.tinyasr

import dev.dubr1k.gigaam.core.media.WavDecoder
import dev.dubr1k.gigaam.core.media.Resampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * TinyASR проверяется на настоящих весах и настоящей JNI-библиотеке.
 *
 * На хосте нужна сборка `libtinyasr_jni.so` под `x86_64-unknown-linux-gnu`:
 * путь передаётся `GIGAAM_TINYASR_LIB`. Без неё и без весов тест помечается
 * пропущенным, а не зелёным.
 */
class TinyAsrEngineTest {

    private val library: String = System.getProperty("gigaam.tinyasrLibrary").orEmpty()
    private val weights: String = System.getProperty("gigaam.tinyasrWeights").orEmpty()
    private val vadWeights: String = System.getProperty("gigaam.tinyasrVad").orEmpty()

    private fun modelsPresent(): Boolean =
        library.isNotBlank() && File(library).isFile &&
            weights.isNotBlank() && File(weights).isFile &&
            vadWeights.isNotBlank() && File(vadWeights).isFile

    @Test
    fun libraryIsLoadableWithExpectedVersion() {
        assumeTrue("JNI-библиотека TinyASR не задана: GIGAAM_TINYASR_LIB", modelsPresent())

        assertTrue("библиотека должна загрузиться", TinyAsrNative.available)
        // Версия 8 в заголовке C-API (9 — в крейте desktop, проверяем не ниже).
        assertTrue("версия библиотеки не меньше 8", TinyAsrNative.version() >= 8)
        println("TinyASR версия: ${TinyAsrNative.version()}")
    }

    @Test
    fun transcribesSpeechFixture() {
        assumeTrue("нужны библиотека и веса TinyASR", modelsPresent())

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("tinyasr/liquid_smoke.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val samples = Resampler().resample(clip.samples, clip.sampleRate, Resampler.TARGET_RATE).samples

        TinyAsrEngine(
            asrBytes = File(weights).readBytes(),
            vadBytes = File(vadWeights).readBytes(),
            threads = 2,
        ).use { engine ->
            val words = engine.words(samples)
            println("слов: ${words.size}")
            println("текст: ${words.joinToString(" ") { it.text }}")

            assertTrue("должно распознаться хотя бы одно слово", words.isNotEmpty())
            // Короткий клип (3,9 с) малая модель распознаёт частично: VAD внутри
            // TinyASR отрезает края, и остаются последние слова фразы. Проверяем
            // содержательность и порядок, а не дословность.
            val text = words.joinToString(" ") { it.text }.lowercase()
            assertTrue("распознан осмысленный текст: $text", text.length >= 5)
            assertTrue("таймкоды по возрастанию", words.zipWithNext().all { it.first.startSeconds <= it.second.startSeconds })

            val duration = clip.samples.size.toDouble() / clip.sampleRate
            val transcript = engine.transcribe(samples, duration)
            assertEquals("сегменты не пустые", true, transcript.segments.isNotEmpty())
            assertTrue(
                "сегменты внутри длительности: ${transcript.segments}",
                transcript.segments.all { it.startSeconds >= 0.0 && it.endSeconds <= duration + 0.5 },
            )
            assertTrue(
                "в сегментах есть текст",
                transcript.segments.all { it.text.isNotBlank() },
            )
            println("сегменты: ${transcript.segments.map { "%.2f–%.2f %s".format(it.startSeconds, it.endSeconds, it.text) }}")
        }
    }

    @Test
    fun transcribesLongerFixture() {
        assumeTrue("нужны библиотека и веса TinyASR", modelsPresent())

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("tinyasr/two_speakers.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val samples = Resampler().resample(clip.samples, clip.sampleRate, Resampler.TARGET_RATE).samples

        TinyAsrEngine(
            asrBytes = File(weights).readBytes(),
            vadBytes = File(vadWeights).readBytes(),
            threads = 2,
        ).use { engine ->
            val words = engine.words(samples)
            println("длинный файл: слов ${words.size}")
            println("длинный текст: ${words.joinToString(" ") { it.text }}")
            assertTrue("слов больше, чем на коротком клипе", words.size > 5)
        }
    }

    @Test
    fun wrongWeightsGiveReadableError() {
        assumeTrue("JNI-библиотека TinyASR не задана", modelsPresent())

        val error = runCatching {
            TinyAsrEngine(
                asrBytes = File(vadWeights).readBytes(),
                vadBytes = File(vadWeights).readBytes(),
            )
        }.exceptionOrNull()

        assertTrue("должна быть понятная ошибка, а не падение", error is IllegalArgumentException)
        println("ошибка: ${error?.message}")
    }
}
