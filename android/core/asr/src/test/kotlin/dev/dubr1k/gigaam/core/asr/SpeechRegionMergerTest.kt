package dev.dubr1k.gigaam.core.asr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Кейсы перенесены из desktop-теста `tests/test_asr_vad.py` дословно:
 * те же входы и те же ожидаемые границы. Если правила слияния разойдутся,
 * это видно здесь, а не на длинной записи.
 */
class SpeechRegionMergerTest {

    private fun merge(vararg regions: Pair<Double, Double>, duration: Double): List<Pair<Double, Double>> =
        SpeechRegionMerger
            .merge(regions.map { SpeechRegion(it.first, it.second) }, audioDuration = duration)
            .map { it.startSeconds to it.endSeconds }

    @Test
    fun preservesOuterBoundariesOfVad() {
        assertEquals(
            listOf(3.11909375 to 19.65659375),
            merge(3.11909375 to 4.5, 4.7 to 9.0, 9.2 to 19.65659375, duration = 20.581587),
        )
    }

    @Test
    fun startsNewChunkAfterCompletedLongRegion() {
        assertEquals(
            listOf(0.0 to 16.0, 16.5 to 25.0),
            merge(0.0 to 10.0, 10.1 to 16.0, 16.5 to 25.0, duration = 25.0),
        )
    }

    @Test
    fun keepsContinuousRegionForOverlapPlanner() {
        assertEquals(listOf(0.0 to 65.0), merge(0.0 to 65.0, duration = 65.0))
    }

    @Test
    fun doesNotShrinkForNestedRegion() {
        assertEquals(listOf(0.0 to 10.0), merge(0.0 to 10.0, 2.0 to 4.0, duration = 10.0))
    }

    @Test
    fun clipsOverlapFromPaddedVad() {
        assertEquals(
            listOf(0.0 to 19.97, 19.97 to 39.91, 39.91 to 59.85),
            merge(0.0 to 19.97, 19.91 to 39.91, 39.85 to 59.85, duration = 59.85),
        )
    }

    @Test
    fun neverReturnsOverlappingBoundaries() {
        val regions = merge(
            0.0 to 16.0,
            15.5 to 34.0,
            33.4 to 40.0,
            39.8 to 60.0,
            duration = 60.0,
        )
        for (index in 1 until regions.size) {
            assert(regions[index].first >= regions[index - 1].second) {
                "регионы перекрываются: ${regions[index - 1]} и ${regions[index]}"
            }
        }
    }

    @Test
    fun ignoresEmptyAndOutOfRangeRegions() {
        assertEquals(emptyList<Pair<Double, Double>>(), merge(duration = 10.0))
        assertEquals(
            listOf(0.0 to 10.0),
            merge(-5.0 to 10.0, 12.0 to 20.0, duration = 10.0),
        )
    }

    @Test
    fun dropsRegionsShorterThanThreshold() {
        assertEquals(emptyList<Pair<Double, Double>>(), merge(0.0 to 0.15, duration = 10.0))
    }
}
