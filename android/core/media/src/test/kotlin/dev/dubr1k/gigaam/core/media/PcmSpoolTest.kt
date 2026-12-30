package dev.dubr1k.gigaam.core.media

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmSpoolTest {
    @get:Rule val folder = TemporaryFolder()
    private val converter = Resampler()

    @Test fun progressComesFromDecodedFramesAndNeverExceedsDuration() {
        val seen = mutableListOf<Float?>()
        PcmSpool.decode(folder.root, converter, 16000, onProgress = { fraction, _ -> seen.add(fraction) }) {
            it.reportDuration(2_000_000)
            repeat(3) { _ -> it.append(FloatArray(16000), 1, 16000) }
        }.close()
        assertEquals(listOf(0.5f, 1f), seen)
    }

    @Test fun interruptionStopsNativePcmCallback() {
        try {
            PcmSpool.decode(folder.root, converter, 16000, 500000) { out ->
                Thread.currentThread().interrupt()
                out.append(FloatArray(1600), 1, 16000)
                fail("ignored cancellation")
            }
        } catch (_: InterruptedException) {
            assertTrue(folder.root.listFiles().orEmpty().isEmpty())
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun interruptedReadClosesAnAlreadyUnlinkedFile() {
        val clip = PcmSpool.decode(folder.root, converter, 16000) {
            it.append(FloatArray(32768) { index -> index.toFloat() }, 1, 16000)
        }
        assertTrue(folder.root.listFiles()!!.isEmpty())
        try {
            clip.use {
                assertArrayEquals(floatArrayOf(16383f, 16384f), it.read(16383, 16385), 0f)
                Thread.currentThread().interrupt()
                it.read(0, 100)
                fail("ignored cancellation")
            }
        } catch (_: InterruptedException) {
            assertThrows(java.io.IOException::class.java) { clip.read(0, 1) }
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun recorderWavUsesOneResamplerAcrossBlocksAndKeepsTheTail() {
        val wav = folder.newFile("rec.wav")
        WavFileWriter(wav, 44100, 2).use { writer ->
            writer.append(ShortArray(41002) { (it * 127).toShort() })
        }
        val reference = converter.resample(WavDecoder().decode(wav.readBytes()).samples, 44100, 16000)
        PcmSpool.decode(folder.root, converter, 16000) { WavDecoder().appendRecording(wav, it) }.use {
            assertArrayEquals(reference.samples, it.read(0, it.sampleCount), 0f)
        }
        assertTrue(wav.isFile)
    }

    @Test fun matchesWholeTrackAcrossIrregularBuffers() {
        for (rate in listOf(8000, 16000, 44100, 48000, 96000)) {
            for (length in listOf(0, 1, 23, 49, 100003)) {
                val mono = FloatArray(length) { kotlin.math.sin(it * 0.123).toFloat() }
                val expected = converter.resample(mono, rate, 16000)
                val actual = PcmSpool.decode(folder.root, converter, 16000, 500000) { out ->
                    var pos = 0
                    while (pos < length) {
                        val count = minOf(length - pos, 1 + pos % 1024)
                        out.append(FloatArray(2 * count) { mono[pos + it / 2] }, 2, rate)
                        pos += count
                    }
                }
                actual.use { assertArrayEquals("$rate/$length", expected.samples, it.read(0, it.sampleCount), 0f) }
            }
        }
        assertEquals(0, folder.root.listFiles()!!.size)
    }

    @Test fun sixteenMinutesOfStereoFitInTheTargetBudget() {
        val frames = 48000 * 16 * 60
        val block = FloatArray(1024 * 2) { if (it % 2 == 0) 0.75f else 0.25f }
        val clip = PcmSpool.decode(folder.root, converter, 16000, 16000L * 16 * 60) { out ->
            repeat(frames / 1024) { out.append(block, 2, 48000) }
        }
        clip.use {
            assertEquals(16000 * 16 * 60, it.sampleCount)
            val middle = it.sampleCount / 2
            assertEquals(0.5f, it.read(middle, middle + 1).single(), 0.00001f)
        }
        assertEquals(0, folder.root.listFiles()!!.size)
    }

    @Test fun rejectsOversizeAndCleansUp() {
        try {
            PcmSpool.decode(folder.root, converter, 16000, 32) { it.append(FloatArray(33), 1, 16000) }
            fail("Missing limit")
        } catch (_: PcmSpool.TooLong) {
            assertEquals(0, folder.root.listFiles()!!.size)
        }
    }

    @Test fun changesRateAndChannelsWithoutDroppingTail() {
        val clip = PcmSpool.decode(folder.root, converter, 16000, 1000) {
            it.append(floatArrayOf(1f, -1f), 2, 16000)
            it.append(FloatArray(480) { 1f }, 1, 48000)
        }
        clip.use {
            assertEquals(161, it.sampleCount)
            assertTrue(it.read(160, 161).single() > 0.5f)
            assertEquals(0f, it.read(0, 1).single(), 0f)
        }
    }
}
