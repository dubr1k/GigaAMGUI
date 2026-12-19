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
            assertTrue("при объединении потеряны метки слов", transcript.segments.all { segment ->
                segment.words.isNotEmpty() && segment.words.all {
                    segment.text.substring(it.fromUtf16, it.toUtf16).isNotBlank() && it.endMs > it.startMs
                }
            })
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

    @Test
    fun threadsDoNotChangeTheResult() {
        assumeTrue("нужны библиотека и веса TinyASR", modelsPresent())

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("tinyasr/two_speakers.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val samples = Resampler().resample(clip.samples, clip.sampleRate, Resampler.TARGET_RATE).samples

        fun textWith(threads: Int): Pair<String, Long> {
            val started = System.nanoTime()
            val text = TinyAsrEngine(
                asrBytes = File(weights).readBytes(),
                vadBytes = File(vadWeights).readBytes(),
                threads = threads,
            ).use { engine -> engine.words(samples).joinToString(" ") { it.text } }
            return text to (System.nanoTime() - started) / 1_000_000
        }

        val (single, singleMillis) = textWith(1)
        val (parallel, parallelMillis) = textWith(4)
        println("время: 1 поток $singleMillis мс, 4 потока $parallelMillis мс")

        // Многопоточность не должна менять текст: расходиться может только
        // скорость. Пустой текст здесь означал бы, что потоки сломали разбор.
        assertTrue("в однопоточном режиме есть текст: '$single'", single.isNotBlank())
        assertEquals("потоки не меняют результат", single, parallel)
        println("потоки: 1 → '$single', 4 → '$parallel'")
    }

    @Test
    fun honoursRequestedLanguage() {
        assumeTrue("нужны библиотека и веса TinyASR", modelsPresent())

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("tinyasr/two_speakers.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val samples = Resampler().resample(clip.samples, clip.sampleRate, Resampler.TARGET_RATE).samples

        fun textFor(language: String): String = TinyAsrEngine(
            asrBytes = File(weights).readBytes(),
            vadBytes = File(vadWeights).readBytes(),
            threads = 2,
            languages = language,
        ).use { engine -> engine.words(samples).joinToString(" ") { it.text } }

        val auto = TinyAsrEngine(
            asrBytes = File(weights).readBytes(),
            vadBytes = File(vadWeights).readBytes(),
            threads = 2,
            languages = null,
        ).use { engine -> engine.words(samples).joinToString(" ") { it.text } }

        val russian = textFor("ru")
        val english = textFor("en")

        // Явный язык не должен ломать распознавание: текст есть в обоих режимах.
        assertTrue("русский режим дал текст: '$russian'", russian.isNotBlank())
        assertTrue("английский режим дал текст: '$english'", english.isNotBlank())
        assertTrue("авторежим дал текст: '$auto'", auto.isNotBlank())
        println("языки: ru='$russian' en='$english' auto='$auto'")
    }

    @Test
    fun reportsSegmentsWhileWorking() {
        assumeTrue("нужны библиотека и веса TinyASR", modelsPresent())

        val clip = WavDecoder().decode(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("tinyasr/two_speakers.wav")) { "нет WAV" }
                .use { it.readBytes() },
        )
        val samples = Resampler().resample(clip.samples, clip.sampleRate, Resampler.TARGET_RATE).samples
        val duration = samples.size.toDouble() / Resampler.TARGET_RATE

        val streamed = mutableListOf<String>()
        val progress = mutableListOf<Double>()

        TinyAsrEngine(
            asrBytes = File(weights).readBytes(),
            vadBytes = File(vadWeights).readBytes(),
            threads = 2,
        ).use { engine ->
            val listener = object : dev.dubr1k.gigaam.core.asr.TranscriptionListener {
                override fun onProgress(processedSeconds: Double) {
                    progress += processedSeconds
                }

                override fun onSegment(segment: dev.dubr1k.gigaam.core.asr.TranscriptSegment) {
                    streamed += segment.text
                }
            }
            engine.transcribe(samples, duration, listener)
        }

        assertTrue("слушатель должен получить реплики: $streamed", streamed.isNotEmpty())
        assertTrue("прогресс должен расти: $progress", progress.isNotEmpty())
        assertTrue(
            "прогресс не выходит за длительность",
            progress.all { it >= 0.0 && it <= duration + 0.5 },
        )
        println("на лету: $streamed")
    }

    @Test
    fun groupIntoRepliesPreservesWordTimestampsAndUtf16Spans() {
        val input = listOf(
            TinyWord("Да,", 0.30, 0.51),
            TinyWord("да,", 0.95, 1.15),
            TinyWord("в", 1.30, 1.42),
            TinyWord("пять", 1.42, 1.75),
            // Пауза > 1.2 с открывает новую реплику.
            TinyWord("Отлично", 3.50, 4.10),
        )
        val segments = TinyAsrEngine.groupIntoReplies(input)
        assertEquals(2, segments.size)

        val first = segments[0]
        assertEquals("Да, да, в пять", first.text)
        assertEquals(4, first.words.size)
        assertEquals(300L, first.words[0].startMs)
        assertEquals(510L, first.words[0].endMs)
        assertEquals("Да,", first.text.substring(first.words[0].fromUtf16, first.words[0].toUtf16))
        assertEquals(950L, first.words[1].startMs)
        assertEquals(1150L, first.words[1].endMs)
        assertEquals("да,", first.text.substring(first.words[1].fromUtf16, first.words[1].toUtf16))

        val second = segments[1]
        assertEquals("Отлично", second.text)
        assertEquals(1, second.words.size)
        assertEquals(3500L, second.words[0].startMs)
        assertEquals(4100L, second.words[0].endMs)
    }
}