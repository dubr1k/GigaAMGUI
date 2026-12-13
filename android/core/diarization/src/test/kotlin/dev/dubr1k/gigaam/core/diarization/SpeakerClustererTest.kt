package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Кластеризация и назначение спикеров проверяются на синтетических данных:
 * здесь важна логика (cannot-link, порог, порядок подписей), а не модель.
 */
class SpeakerClustererTest {

    @Test
    fun manualCountOverridesSameWindowRestriction() {
        val data = result(listOf(unit(1f, 0f), unit(0f, 1f)), listOf(0, 0), listOf(0, 1))
        assertEquals(setOf(0), SpeakerClusterer(numSpeakers = 1).cluster(data).toSet())
    }

    @Test
    fun distantWindowsDoNotAliasAfter64Steps() {
        val data = result(List(3) { unit(1f, 0f) }, listOf(0, 1, 64), List(3) { 0 })
        assertEquals(setOf(0), SpeakerClusterer().cluster(data).toSet())
    }

    private fun result(vectors: List<FloatArray>, windows: List<Int>, local: List<Int>): EmbeddingResult =
        EmbeddingResult(
            embeddings = vectors.toTypedArray(),
            valid = BooleanArray(vectors.size) { true },
            windowIndices = windows.toIntArray(),
            localSpeakers = local.toIntArray(),
        )

    private fun unit(vararg values: Float): FloatArray {
        var norm = 0.0
        for (value in values) norm += value.toDouble() * value
        val length = kotlin.math.sqrt(norm).toFloat()
        return FloatArray(values.size) { values[it] / length }
    }

    @Test
    fun separatesTwoClearlyDifferentVoices() {
        val a = unit(1f, 0f, 0f, 0f)
        val b = unit(0f, 0f, 0f, 1f)
        val data = result(
            vectors = listOf(a, b, FloatArray(a.size) { a[it] * 0.9f }, b.copyOf()),
            windows = listOf(0, 0, 1, 1),
            local = listOf(0, 1, 0, 1),
        )

        val labels = SpeakerClusterer(threshold = 0.6f).cluster(data)

        assertEquals("голос A в окне 0", labels[0], labels[2])
        assertEquals("голос B в окне 0", labels[1], labels[3])
        assertTrue("A и B — разные кластеры", labels[0] != labels[1])
        assertEquals("нумерация с нуля", setOf(0, 1), labels.toSet())
    }

    @Test
    fun sameWindowIsNeverMergedIntoOneCluster() {
        val identical = unit(1f, 1f, 1f)
        val data = result(
            vectors = listOf(identical, identical),
            windows = listOf(0, 0),
            local = listOf(0, 1),
        )

        val labels = SpeakerClusterer(threshold = 0.6f).cluster(data)

        assertTrue("двое в одном окне не могут быть одним человеком", labels[0] != labels[1])
    }

    @Test
    fun forcedSpeakerCountIsHonoured() {
        val a = unit(1f, 0f, 0f)
        val b = unit(0.9f, 0.2f, 0f)
        val c = unit(0.8f, 0.3f, 0f)
        val data = result(
            vectors = listOf(a, b, c),
            windows = listOf(0, 1, 2),
            local = listOf(0, 0, 0),
        )

        val labels = SpeakerClusterer(threshold = 0.01f, numSpeakers = 2).cluster(data)

        assertEquals("ровно два кластера", 2, labels.toSet().size)
    }

    @Test
    fun invalidRowsStayUnlabelled() {
        val data = EmbeddingResult(
            embeddings = Array(2) { FloatArray(3) { 1f } },
            valid = booleanArrayOf(true, false),
            windowIndices = intArrayOf(0, 1),
            localSpeakers = intArrayOf(0, 0),
        )

        val labels = SpeakerClusterer().cluster(data)

        assertEquals(0, labels[0])
        assertEquals(-1, labels[1])
    }
}

/** Назначение спикера реплике: перекрытие, середина, ближайший отрезок. */
class SpeakerAssignmentTest {

    private val turns = listOf(
        SpeakerTurn(0.0, 4.0, 0),
        SpeakerTurn(4.5, 9.0, 1),
        SpeakerTurn(9.5, 12.0, 0),
    )

    @Test
    fun picksSpeakerWithLargestOverlap() {
        // 3,9–6,0 пересекается с репликой первого на 0,1 с, второго — на 1,5 с.
        assertEquals(1, SpeakerAssignment.speakerFor(turns, 3.9, 6.0))
        assertEquals(0, SpeakerAssignment.speakerFor(turns, 0.0, 5.0))
    }

    @Test
    fun fallsBackToMiddlePointWhenNoOverlap() {
        assertEquals(1, SpeakerAssignment.speakerFor(turns, 4.2, 4.4))
    }

    @Test
    fun fallsBackToNearestTurnOutsideSpeech() {
        assertEquals(0, SpeakerAssignment.speakerFor(turns, -1.0, -0.5))
        assertEquals(0, SpeakerAssignment.speakerFor(turns, 13.0, 13.5))
    }

    @Test
    fun emptyTurnsGiveNull() {
        assertNull(SpeakerAssignment.speakerFor(emptyList(), 0.0, 1.0))
    }

    @Test
    fun transcriptGetsSpeakerNames() {
        val transcript = Transcript(
            segments = listOf(
                TranscriptSegment(0.0, 3.0, "Добрый день."),
                TranscriptSegment(4.6, 8.0, "Начнём."),
            ),
            durationSeconds = 12.0,
        )

        val diarized = transcript.withSpeakers(turns)

        assertEquals("Спикер 1", diarized.segments[0].speaker)
        assertEquals("Спикер 2", diarized.segments[1].speaker)
        assertEquals("Добрый день.", diarized.segments[0].text)
    }

    @Test
    fun customNamesAreUsed() {
        val transcript = Transcript(listOf(TranscriptSegment(0.0, 3.0, "Текст.")), 3.0)

        val diarized = transcript.withSpeakers(turns) { "Гость ${it + 1}" }

        assertEquals("Гость 1", diarized.segments.first().speaker)
    }
}
