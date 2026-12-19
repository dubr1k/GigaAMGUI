package dev.dubr1k.gigaam.core.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Правила CTC проверяются на синтетических логитах, без модели. */
class CtcDecoderTest {

    private val alphabet = listOf("<unk>", "▁", "а", "б", "в")
    private val vocabulary = Vocabulary(alphabet)

    /** Кадр с единицей в нужном классе и нулями в остальных. */
    private fun frame(best: Int, classes: Int = 5): FloatArray = FloatArray(classes) { index ->
        if (index == best) 1f else 0f
    }

    private fun frames(vararg best: Int): Array<FloatArray> = best.map { frame(it) }.toTypedArray()

    @Test
    fun collapsesRepeatedFrames() {
        assertEquals(listOf(2), CtcDecoder.decode(frames(2, 2, 2), classes = 5, blankIndex = 0))
    }

    @Test
    fun blankSeparatesRepeatedTokens() {
        // «а», blank, «а» — это две буквы, а не одна: правило CTC.
        assertEquals(
            listOf(2, 2),
            CtcDecoder.decode(frames(2, 0, 2), classes = 5, blankIndex = 0),
        )
    }

    @Test
    fun dropsLeadingAndTrailingBlank() {
        assertEquals(
            listOf(3),
            CtcDecoder.decode(frames(0, 0, 3, 0, 0), classes = 5, blankIndex = 0),
        )
    }

    @Test
    fun picksArgmaxPerFrame() {
        val scores = arrayOf(
            floatArrayOf(0.1f, 0.2f, 0.7f, 0.0f, 0.0f),
            floatArrayOf(0.6f, 0.1f, 0.2f, 0.1f, 0.0f),
        )
        // Второй кадр — blank: он не попадает в токены, но и не склеивает соседей.
        assertEquals(listOf(2), CtcDecoder.decode(scores, classes = 5, blankIndex = 0))
    }

    @Test
    fun decodesTextWithWordSeparator() {
        val tokens = CtcDecoder.decode(frames(2, 1, 3), classes = 5, blankIndex = 0)
        assertEquals("а б", vocabulary.decode(tokens))
    }

    @Test
    fun vocabularyParsesAndValidatesIndexes() {
        val parsed = Vocabulary.parse("<unk> 0\n▁ 1\nа 2\n<blk> 3\n")
        assertEquals(4, parsed.size)
        assertEquals(3, parsed.blankIndex)
        assertEquals("а", parsed.decode(listOf(2)))

        assertThrows(IllegalArgumentException::class.java) {
            Vocabulary.parse("<unk> 0\nа 2\n")
        }
    }

    @Test
    fun decodeWithFramesTracksRunStartAndEndAcrossBlanks() {
        // [A, A, blank, A] → tokens [A, A], starts [0, 3], ends [1, 3].
        val decoded = CtcDecoder.decodeWithFrames(frames(2, 2, 0, 2), classes = 5, blankIndex = 0)
        assertEquals(listOf(2, 2), decoded.map { it.token })
        assertEquals(listOf(0, 3), decoded.map { it.startFrame })
        assertEquals(listOf(1, 3), decoded.map { it.endFrame })
    }

    @Test
    fun vocabularyBuildTimedWordsHandlesSpacesSentencePieceAndPunctuation() {
        // Обычные пробелы (символьный CTC).
        val charVocab = Vocabulary(listOf(" ", "д", "а", "в", "<blk>"))
        val charTokens = intArrayOf(1, 2, 0, 1, 2, 0, 3)
        val charStarts = intArrayOf(2, 3, 5, 10, 11, 13, 20)
        val charEnds = intArrayOf(2, 4, 5, 10, 12, 13, 21)
        val charText = charVocab.decode(charTokens.toList())
        assertEquals("да да в", charText)
        val charWords = charVocab.buildTimedWords(
            tokenIds = charTokens,
            tokenStartFrames = charStarts,
            tokenEndFrames = charEnds,
            frameDurationMs = 40.0,
            windowDurationMs = 1000L,
            filterBlank = true,
        )
        assertEquals(3, charWords.size)
        assertEquals(listOf("да", "да", "в"), charWords.map { charText.substring(it.fromUtf16, it.toUtf16) })
        assertEquals(80L, charWords[0].startMs)
        assertEquals(200L, charWords[0].endMs)
        assertEquals(400L, charWords[1].startMs)
        assertEquals(520L, charWords[1].endMs)
        assertEquals(800L, charWords[2].startMs)

        // SentencePiece ▁, пунктуация и общий кадр RNN-T + последний индекс словаря (как у v4).
        val spVocab = Vocabulary(listOf("▁Да", ",", "▁да", "▁в", ".—"))
        val spTokens = intArrayOf(0, 1, 2, 3, 4)
        // Два слова на одном кадре (frame 10): «▁да» и «▁в» — должны остаться монотонными с end > start.
        val spFrames = intArrayOf(2, 3, 10, 10, 12)
        val spText = spVocab.render(spTokens.toList())
        assertEquals("Да, да в.—", spText)
        val spWords = spVocab.buildTimedWords(
            tokenIds = spTokens,
            tokenStartFrames = spFrames,
            tokenEndFrames = null,
            frameDurationMs = 40.0,
            windowDurationMs = 800L,
            filterBlank = false,
        )
        assertEquals(3, spWords.size)
        assertEquals(listOf("Да,", "да", "в.—"), spWords.map { spText.substring(it.fromUtf16, it.toUtf16) })
        assertEquals(80L, spWords[0].startMs)
        assertEquals(400L, spWords[1].startMs)
        assertTrue(spWords[1].endMs > spWords[1].startMs)
        assertTrue(spWords[2].startMs >= spWords[1].endMs)
        assertTrue(spWords[2].endMs > spWords[2].startMs)
    }
}
