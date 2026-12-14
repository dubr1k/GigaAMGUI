package dev.dubr1k.gigaam.core.media

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmSpoolTest {
    @get:Rule val folder = TemporaryFolder()
    private val converter = Resampler()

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
                assertArrayEquals("$rate/$length", expected.samples, actual.samples, 0f)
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
        assertEquals(16000 * 16 * 60, clip.samples.size)
        assertEquals(0.5f, clip.samples[clip.samples.size / 2], 0.00001f)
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
        assertEquals(161, clip.samples.size)
        assertEquals(0f, clip.samples.first(), 0f)
        assertTrue(clip.samples.last() > 0.5f)
    }
}
