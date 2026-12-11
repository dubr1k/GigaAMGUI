package dev.dubr1k.gigaam.core.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
}
