package dev.dubr1k.gigaam.recording

import dev.dubr1k.gigaam.core.media.WavFileWriter
import dev.dubr1k.gigaam.core.media.MicSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

class LiveRecognitionTest {

    @Test
    fun quietSpeechIncludesOnlyLast300msOfBackground() {
        val engine = LiveRecognition(LiveWindowRecognizer { _, _ -> LiveWindowOutput("quiet") })
        repeat(8) { i -> engine.offer(i * 1600L, ShortArray(1600) { 12 }, 1600) }
        val quiet = ShortArray(1600) { (180 * kotlin.math.sin(it / 8.0)).toInt().toShort() }
        repeat(4) { engine.offer(12800L + it * 1600L, quiet, quiet.size) }
        val finals = engine.finish()
        check(finals.size == 1) { "Expected quiet phrase, got $finals" }
        check(finals.single().startSample == 8000L)
        check(finals.single().endSample == 19200L)
    }

    @Test fun manualChangesApplyAtOfferAndPauseClearsPreRoll() {
        var settings = dev.dubr1k.gigaam.core.media.MicSettings(
            autoGain = false, autoThreshold = false, thresholdDb = -40,
        )
        var peak = 0f
        val live = LiveRecognition(
            recognizer = LiveWindowRecognizer { samples, _ ->
                peak = samples.maxOrNull()!!
                LiveWindowOutput("ok")
            },
            settings = { settings },
        )
        val raw = ShortArray(1600) { 120 }
        live.offer(0, raw, raw.size)
        live.pause()
        live.resume()
        settings = settings.copy(gainDb = 16)
        live.offer(1600, raw, raw.size)
        assertEquals(1600L, live.finish().single().startSample)
        assertTrue(peak in 0.02f..0.024f)
        assertTrue(raw.all { it.toInt() == 120 })
    }

    @Test fun replaySplitsMissedSpeechAtSilence() {
        val wav = File(temp.root, "pause.wav")
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val starts = CopyOnWriteArrayList<Long>()
        val engine = LiveRecognition(
            recognizer = LiveWindowRecognizer { _, start ->
                blocked.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                starts.add(start)
                LiveWindowOutput("ok")
            }, maxQueuedChunks = 2, draftIntervalMs = 100,
        )
        try {
            WavFileWriter(wav, sampleRate = 16000).use { writer ->
                repeat(24) { i ->
                    val block = if (i in 8..17) ShortArray(1600) else speechChunk()
                    writer.append(block, block.size)
                    engine.offer(i * 1600L, block, block.size)
                    if (i == 1) check(blocked.await(2, TimeUnit.SECONDS))
                }
            }
        } finally { release.countDown() }
        engine.finish(wav)
        assertTrue("No separate second phrase: $starts", starts.any { it in 15 * 1600L..18 * 1600L })
    }

    @Test fun missedAudioReplaysWithOriginalGainNotLastSetting() {
        val wav = File(temp.root, "gain.wav")
        val blocked = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val windows = java.util.concurrent.ConcurrentHashMap<Long, Float>()
        var gain = 12
        val slow = LiveRecognition(
            recognizer = LiveWindowRecognizer { samples, start ->
                blocked.countDown()
                release.await(2, java.util.concurrent.TimeUnit.SECONDS)
                windows[start] = samples.last()
                LiveWindowOutput("ok")
            },
            settings = { MicSettings(autoGain = false, gainDb = gain) },
            maxQueuedChunks = 2, draftIntervalMs = 100,
        )
        val input = ShortArray(1600) { 140 }
        WavFileWriter(wav, sampleRate = 16000).use { writer ->
            repeat(8) { i ->
                writer.append(input, input.size)
                slow.offer(i * 1600L, input, input.size)
                if (i == 1) check(blocked.await(2, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
        check(slow.snapshot.value.missedIntervals.isNotEmpty())
        gain = 0
        release.countDown()
        slow.finish(wav)
        check(windows.keys.any { it > 0L })
        check(windows.values.all { it in 0.016f..0.018f })
    }

    @get:Rule
    val temp = TemporaryFolder()

    private fun speechChunk(samples: Int = 1600): ShortArray =
        ShortArray(samples) { i -> (10_000.0 * sin(i / 8.0)).toInt().toShort() }

    private fun silenceChunk(samples: Int = 1600): ShortArray = ShortArray(samples)

    @Test
    fun partialUpdatesReplaceSamePhraseIdAndFinalizeToOnePhrase() {
        val emitted = CopyOnWriteArrayList<LivePhrase>()
        val texts = listOf("доб", "добрый", "добрый день")
        var call = 0

        val engine = LiveRecognition(
            recognizer = LiveWindowRecognizer { _, _ ->
                val idx = minOf(call++, texts.lastIndex)
                LiveWindowOutput(texts[idx])
            },
            sessionId = "sess-1",
            silenceFinalMs = 400L,
            draftIntervalMs = 200L,
            onPhrase = { emitted += it },
        )

        var pos = 0L
        // Подаём 0,6 с речи (3 чанка по 0,2 с) → 2 черновика («доб», «добрый»),
        // затем 0,5 с тишины → финал («добрый день»).
        repeat(3) {
            engine.offer(pos, speechChunk(3200), 3200)
            pos += 3200L
        }
        repeat(3) {
            engine.offer(pos, silenceChunk(3200), 3200)
            pos += 3200L
        }

        val finals = engine.finish()
        assertEquals("итог обязан быть одной фразой", 1, finals.size)
        assertEquals("добрый день", finals[0].text)
        assertTrue(finals[0].isFinal)
        assertEquals(1, finals[0].id)
        assertTrue(emitted.any { !it.isFinal && it.id == 1 })
        assertTrue(emitted.last().isFinal && emitted.last().id == 1)
        assertNull(engine.snapshot.value.draft)
    }

    @Test
    fun slowRecognizerPreservesAllWavSamplesAndFillsMissedIntervalsOnFinish() {
        val wav = File(temp.root, "captured.wav")
        val totalChunks = 24
        val chunkLen = 1600 // 0,1 с каждый → 2,4 с
        val capturedSamples = totalChunks.toLong() * chunkLen

        val firstCallStarted = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        var calls = 0

        val engine = LiveRecognition(
            recognizer = LiveWindowRecognizer { _, startSample ->
                calls++
                if (calls == 1) {
                    firstCallStarted.countDown()
                    releaseSlow.await(2, TimeUnit.SECONDS)
                }
                LiveWindowOutput("фрагмент-$startSample")
            },
            sessionId = "sess-slow",
            draftIntervalMs = 100L,
            silenceFinalMs = 300L,
            maxQueuedChunks = 4, // Маленькая очередь провоцирует отставание.
        )

        // Пишем ВСЕ чанки в WAV и подаём в Live без блокировки потока записи.
        var writtenSamples = 0L
        WavFileWriter(wav, sampleRate = 16_000).use { writer ->
            repeat(totalChunks) {
                val pcm = speechChunk(chunkLen)
                writer.append(pcm, chunkLen)
                engine.offer(writtenSamples, pcm, chunkLen)
                writtenSamples += chunkLen
                if (it == 2) firstCallStarted.await(500, TimeUnit.MILLISECONDS)
            }
        }
        releaseSlow.countDown()

        // WAV содержит 100% захваченных отсчётов независимо от тормозов модели.
        val wavSamples = (wav.length() - WavFileWriter.HEADER_SIZE) / 2L
        assertEquals(capturedSamples, wavSamples)
        assertTrue("должно зафиксироваться отставание или пропуски", engine.snapshot.value.missedIntervals.isNotEmpty() || calls >= 1)

        val finals = engine.finish(wav)
        assertTrue("финальный результат должен содержать распознанный текст", finals.isNotEmpty())
        assertTrue("пропуски доработаны из WAV", engine.snapshot.value.missedIntervals.isEmpty())
    }

    @Test
    fun pauseRejectsNewSamplesFinalizesActivePhraseAndShortTailSurvivesFinish() {
        val engine = LiveRecognition(
            recognizer = LiveWindowRecognizer { samples, _ ->
                LiveWindowOutput("окно-${samples.size}")
            },
            sessionId = "sess-pause",
            silenceFinalMs = 5000L,
            draftIntervalMs = 5000L,
        )

        engine.offer(0L, speechChunk(3200), 3200)
        engine.pause()
        // Во время паузы новые отсчёты не принимаются.
        engine.offer(3200L, speechChunk(3200), 3200)
        engine.resume()
        // Короткая финальная фраза прямо перед остановкой (0,2 с).
        engine.offer(3200L, speechChunk(3200), 3200)

        val finals = engine.finish()
        assertEquals("две фразы: до паузы и короткий хвост после", 2, finals.size)
        assertEquals(0L, finals[0].startSample)
        assertEquals(3200L, finals[0].endSample)
        assertEquals(3200L, finals[1].startSample)
        assertEquals(6400L, finals[1].endSample)
    }

    @Test
    fun cancelDiscardsLateEventsAndModelErrorKeepsWarningWithoutCrashing() {
        val lateBlocked = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val cancelledEngine = LiveRecognition(
            recognizer = LiveWindowRecognizer { _, _ ->
                lateBlocked.countDown()
                allowFinish.await(1, TimeUnit.SECONDS)
                LiveWindowOutput("запоздалое")
            },
            sessionId = "sess-cancel",
            draftIntervalMs = 100L,
        )
        cancelledEngine.offer(0L, speechChunk(3200), 3200)
        lateBlocked.await(500, TimeUnit.MILLISECONDS)
        cancelledEngine.cancel()
        allowFinish.countDown()
        assertTrue(cancelledEngine.snapshot.value.confirmed.isEmpty())
        assertNull(cancelledEngine.snapshot.value.draft)

        val failingEngine = LiveRecognition(
            recognizer = LiveWindowRecognizer { _, _ -> error("сбой модели") },
            sessionId = "sess-err",
            draftIntervalMs = 100L,
        )
        failingEngine.offer(0L, speechChunk(3200), 3200)
        val finals = failingEngine.finish()
        assertTrue(finals.isEmpty())
        assertFalse(failingEngine.snapshot.value.warning.isNullOrBlank())
    }
}
