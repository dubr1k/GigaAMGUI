package dev.dubr1k.gigaam.core.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordAlignmentTest {

    @Test
    fun `aligns repeated words on character CTC log probs without altering text`() {
        val vocab = Vocabulary(listOf(" ", "д", "а", "в", "п", "я", "т", "ь", "<blk>"))
        val blank = vocab.blankIndex
        val idx = vocab.tokens.withIndex().associate { (i, t) -> t to i }

        val frames = 65
        val logProbs = Array(frames) {
            FloatArray(vocab.size) { -8.0f }.also { it[blank] = -0.05f }
        }
        fun paint(start: Int, chars: String) {
            var t = start
            for (ch in chars) {
                repeat(2) {
                    logProbs[t].fill(-8.0f)
                    logProbs[t][idx[ch.toString()]!!] = -0.02f
                    t++
                }
            }
        }
        paint(8, "да")    // 320..480 ms
        paint(24, "да")   // 960..1120 ms
        paint(52, "в")    // 2080..2160 ms
        paint(56, "пять") // 2240..2560 ms

        val text = "Да, да, в пять!"
        val words = WordAlignment.alignLogProbs(
            text = text,
            logProbs = logProbs,
            vocabulary = vocab,
            frameDurationMs = 40.0,
            windowStartMs = 10_000L,
        )

        assertEquals(4, words.size)
        assertEquals(listOf("Да,", "да,", "в", "пять!"), words.map { text.substring(it.fromUtf16, it.toUtf16) })
        assertTrue(words.all { it.origin == WordOrigin.ALIGNED })
        assertEquals(10_320L, words[0].startMs)
        assertEquals(10_960L, words[1].startMs)
        assertEquals(11_120L, words[1].endMs)
        assertEquals(12_080L, words[2].startMs)
        assertEquals(12_240L, words[3].startMs)
    }

    @Test
    fun `aligns BPE vocab and skips unalignable OOV word via wildcard`() {
        val vocab = Vocabulary(listOf("▁да", "▁в", "▁пя", "ть", "<blk>"))
        val blank = vocab.blankIndex
        val idx = vocab.tokens.withIndex().associate { (i, t) -> t to i }

        val logProbs = Array(40) {
            FloatArray(vocab.size) { -8.0f }.also { it[blank] = -0.05f }
        }
        fun setTok(frame: Int, tok: String) {
            logProbs[frame].fill(-8.0f)
            logProbs[frame][idx[tok]!!] = -0.02f
        }
        setTok(5, "▁да")
        setTok(6, "▁да")
        setTok(20, "▁в")
        setTok(25, "▁пя")
        setTok(28, "ть")

        val text = "Да, 123, в пять"
        val words = WordAlignment.alignLogProbs(
            text = text,
            logProbs = logProbs,
            vocabulary = vocab,
            frameDurationMs = 40.0,
        )

        assertEquals(3, words.size)
        assertEquals(listOf("Да,", "в", "пять"), words.map { text.substring(it.fromUtf16, it.toUtf16) })
        assertEquals(200L, words[0].startMs)
        assertEquals(800L, words[1].startMs)
        assertEquals(1000L, words[2].startMs)
        assertEquals(1160L, words[2].endMs)
    }

    @Test
    fun `returns empty list when CTC confidence is low`() {
        val vocab = Vocabulary(listOf(" ", "д", "а", "<blk>"))
        val logProbs = Array(20) {
            FloatArray(vocab.size) { -5.0f }.also { it[vocab.blankIndex] = -0.01f }
        }
        val words = WordAlignment.alignLogProbs(
            text = "Да да",
            logProbs = logProbs,
            vocabulary = vocab,
            frameDurationMs = 40.0,
        )
        assertTrue(words.isEmpty())
    }
}
