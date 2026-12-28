package dev.dubr1k.gigaam.core.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Сегментация проверяется на синтетических вероятностях: так видно поведение
 * порогов, паддинга и принудительного разрезания длинной речи.
 */
class VadSegmentationTest {

    private val hop = VadSegmentation.HOP_SIZE
    private val rate = VadSegmentation.SAMPLE_RATE

    private fun probabilities(vararg spans: Pair<Int, Int>, frames: Int): FloatArray =
        FloatArray(frames) { index ->
            if (spans.any { index >= it.first && index < it.second }) 0.9f else 0.05f
        }

    @Test
    fun findsSingleSpeechSpan() {
        // 10 кадров речи из 30, затем тишина.
        val probs = probabilities(5 to 15, frames = 30)
        val segments = VadSegmentation.findSegments(probs)

        assertEquals(1, segments.size)
        assertEquals(5L * hop, segments[0].startSample)
        assertEquals(15L * hop, segments[0].endSample)
    }

    @Test
    fun hysteresisHoldsWeakFramesInsideSpeech() {
        val probs = FloatArray(20) { 0.05f }
        for (index in 4 until 8) probs[index] = 0.9f
        probs[8] = 0.4f // выше 0,35 — речь не прерывается
        for (index in 9 until 12) probs[index] = 0.9f

        val segments = VadSegmentation.findSegments(probs)
        assertEquals(1, segments.size)
        assertEquals(4L * hop, segments[0].startSample)
        assertEquals(12L * hop, segments[0].endSample)
    }

    @Test
    fun dropsTooShortBurst() {
        // 3 кадра — 96 мс, меньше 250 мс порога.
        val probs = probabilities(3 to 6, frames = 40)
        val merged = VadSegmentation.mergeSegments(VadSegmentation.findSegments(probs), waveformLength = 40L * hop)

        assertTrue("короткий всплеск должен быть отброшен", merged.isEmpty())
    }

    @Test
    fun padsSpeechByThirtyMilliseconds() {
        val probs = probabilities(10 to 40, frames = 60)
        val merged = VadSegmentation.mergeSegments(VadSegmentation.findSegments(probs), waveformLength = 60L * hop)

        assertEquals(1, merged.size)
        val pad = 30L * rate / 1000
        assertEquals(10L * hop - pad, merged[0].startSample)
        assertEquals(40L * hop + pad, merged[0].endSample)
    }

    @Test
    fun splitsSpeechLongerThanTwentySeconds() {
        val frames = 900 // 28,8 с при шаге 32 мс
        val probs = FloatArray(frames) { 0.9f }
        val merged = VadSegmentation.mergeSegments(
            VadSegmentation.findSegments(probs),
            waveformLength = frames.toLong() * hop,
        )

        assertTrue("длинная речь должна быть разрезана: ${merged.size}", merged.size >= 2)
        assertTrue(merged.all { it.durationSamples <= 20L * rate })
    }

    @Test
    fun paddedLastFrameDoesNotHideTheEndOfContinuousSpeech() {
        val length = 20_165L * rate / 1000
        val frames = ((length + hop - 1) / hop).toInt()
        val regions = VadSegmentation.speechRegions(FloatArray(frames) { 0.9f }, length)
        val merged = SpeechRegionMerger.merge(regions, length.toDouble() / rate)
        assertEquals(20.165, merged.last().endSeconds, 1e-9)
    }

    @Test
    fun convertsToSecondsRegions() {
        val probs = probabilities(0 to 50, frames = 50)
        val regions = VadSegmentation.speechRegions(probs, waveformLength = 50L * hop)

        assertEquals(1, regions.size)
        assertEquals(0.0, regions[0].startSeconds, 1e-9)
        assertEquals(50 * 0.032, regions[0].endSeconds, 1e-9)
    }

    @Test
    fun emptyProbabilitiesGiveNoRegions() {
        assertTrue(VadSegmentation.speechRegions(FloatArray(0), waveformLength = 0).isEmpty())
    }
}
