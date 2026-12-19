package dev.dubr1k.gigaam.core.diarization

import dev.dubr1k.gigaam.core.asr.TargetLevel
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.WordEditMapper
import dev.dubr1k.gigaam.core.asr.WordOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerTimingTest {

    @Test
    fun withSpeakersPreservesWordTimestamps() {
        val words = listOf(
            TimedWord(300L, 510L, 0, 2, WordOrigin.ASR),
            TimedWord(950L, 1150L, 4, 6, WordOrigin.ASR),
        )
        val transcript = Transcript(
            segments = listOf(TranscriptSegment(0.3, 2.55, "Да, да, в пять", null, words)),
            durationSeconds = 3.0,
        )
        val assigned = transcript.withSpeakers(listOf(SpeakerTurn(0.0, 3.0, 0)))
        assertEquals("Спикер 1", assigned.segments[0].speaker)
        assertEquals(words, assigned.segments[0].words)
    }

    @Test
    fun alignSpeakersSplitsWordsAcrossPartsWithRebasedUtf16Spans() {
        val text = "Привет мир пока всем"
        val words = listOf(
            TimedWord(100L, 400L, 0, 6),    // Привет
            TimedWord(450L, 800L, 7, 10),   // мир
            TimedWord(1500L, 1900L, 11, 15), // пока
            TimedWord(1950L, 2400L, 16, 20), // всем
        )
        val transcript = Transcript(
            segments = listOf(TranscriptSegment(0.0, 2.5, text, null, words)),
            durationSeconds = 2.5,
        )
        val turns = listOf(
            SpeakerTurn(0.0, 1.0, 0),
            SpeakerTurn(1.4, 2.5, 1),
        )
        val aligned = transcript.alignSpeakers(
            turns = turns,
            prefixes = { _, _ -> listOf("Привет мир", text) },
            recognize = { "" },
        )
        assertEquals(2, aligned.segments.size)
        assertEquals("Привет мир", aligned.segments[0].text)
        assertEquals(2, aligned.segments[0].words.size)
        assertEquals("мир", aligned.segments[0].text.substring(aligned.segments[0].words[1].fromUtf16, aligned.segments[0].words[1].toUtf16))

        assertEquals("пока всем", aligned.segments[1].text)
        assertEquals(2, aligned.segments[1].words.size)
        assertEquals(1500L, aligned.segments[1].words[0].startMs)
        assertEquals(0, aligned.segments[1].words[0].fromUtf16)
        assertEquals("пока", aligned.segments[1].text.substring(aligned.segments[1].words[0].fromUtf16, aligned.segments[1].words[0].toUtf16))
        assertEquals("всем", aligned.segments[1].text.substring(aligned.segments[1].words[1].fromUtf16, aligned.segments[1].words[1].toUtf16))
    }

    @Test
    fun readingBlocksMapSecondHalfOfMergedReplyToSecondSourceSegment() {
        val seg0 = TranscriptSegment(
            startSeconds = 0.3,
            endSeconds = 2.55,
            text = "Первая часть.",
            speaker = "Спикер 1",
            words = listOf(
                TimedWord(300L, 900L, 0, 6),
                TimedWord(1000L, 1600L, 7, 13),
            ),
        )
        val seg1 = TranscriptSegment(
            startSeconds = 5.0,
            endSeconds = 7.2,
            text = "Вторая часть.",
            speaker = "Спикер 1",
            words = listOf(
                TimedWord(5000L, 5800L, 0, 6),
                TimedWord(5900L, 6500L, 7, 13),
            ),
        )
        val blocks = SpeakerAssignment.readingBlocks(listOf(seg0, seg1))
        assertEquals(1, blocks.size)
        val block = blocks[0]
        assertEquals("Первая часть. Вторая часть.", block.text)
        assertEquals(2, block.parts.size)
        assertEquals(0, block.parts[0].segmentIndex)
        assertEquals(1, block.parts[1].segmentIndex)

        // Нажатие во второй половине объединённой реплики ведёт во второй исходный фрагмент.
        val secondOffset = block.text.indexOf("Вторая")
        val target = block.targetAtUtf16(secondOffset)
        assertNotNull(target)
        assertEquals(1, target!!.segmentId)
        assertEquals(5000L, target.startMs)
        assertEquals(TargetLevel.WORD, target.level)

        // Если у второй части нет меток слов — клик ведёт на начало второго исходного фрагмента.
        val blockNoWords = SpeakerAssignment.readingBlocks(listOf(seg0.copy(words = emptyList()), seg1.copy(words = emptyList())))[0]
        val segTarget = blockNoWords.targetAtUtf16(secondOffset)
        assertEquals(1, segTarget!!.segmentId)
        assertEquals(5000L, segTarget.startMs)
        assertEquals(TargetLevel.SEGMENT, segTarget.level)
    }

    @Test
    fun editWordMapperTransfersUnambiguousMatchesAndDropsAmbiguousInsertions() {
        val oldText = "Да, да, встречаемся в пять"
        val oldWords = listOf(
            TimedWord(300L, 510L, 0, 3),
            TimedWord(950L, 1150L, 4, 7),
            TimedWord(1400L, 2000L, 8, 19),
            TimedWord(2100L, 2220L, 20, 21),
            TimedWord(2220L, 2550L, 22, 26),
        )
        // Заменяем «встречаемся» на «увидимся завтра» — префикс «Да, да,» и суффикс «в пять» сохраняют метки.
        val newText = "Да, да, увидимся завтра в пять"
        val mapped = WordEditMapper.preserveTimingsOnEdit(oldText, newText, oldWords)
        val mappedTexts = mapped.map { newText.substring(it.fromUtf16, it.toUtf16) }
        assertEquals(listOf("Да,", "да,", "в", "пять"), mappedTexts)
        assertEquals(950L, mapped[1].startMs)
        assertEquals(2100L, mapped[2].startMs)
        assertEquals(2220L, mapped[3].startMs)

        // Неоднозначная вставка повтора «да» внутри изменённого места не получает ложного времени.
        val ambig = WordEditMapper.preserveTimingsOnEdit(
            oldText = "Да, да, в пять",
            newText = "Нет, да, в пять",
            oldWords = listOf(
                TimedWord(300L, 510L, 0, 3),
                TimedWord(950L, 1150L, 4, 7),
                TimedWord(2100L, 2220L, 8, 9),
                TimedWord(2220L, 2550L, 10, 14),
            ),
        )
        val ambigTexts = ambig.map { "Нет, да, в пять".substring(it.fromUtf16, it.toUtf16) }
        assertEquals(listOf("в", "пять"), ambigTexts)
        assertTrue(ambig.all { it.startMs >= 2100L })
    }
}
