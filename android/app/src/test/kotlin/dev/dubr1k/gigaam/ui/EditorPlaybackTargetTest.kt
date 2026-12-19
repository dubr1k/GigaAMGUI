package dev.dubr1k.gigaam.ui

import dev.dubr1k.gigaam.core.asr.PlaybackTarget
import dev.dubr1k.gigaam.core.asr.TargetLevel
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.WordEditMapper
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.Edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorPlaybackTargetTest {

    private val original = HistoryRecord(
        id = "rec-1",
        fileName = "a.wav",
        createdAtMillis = 0L,
        durationSeconds = 5.0,
        segments = listOf(
            TranscriptSegment(
                startSeconds = 0.3,
                endSeconds = 2.8,
                text = "Да, да, в пять",
                words = listOf(
                    TimedWord(300L, 500L, 0, 2),
                    TimedWord(900L, 1100L, 4, 6),
                    TimedWord(2100L, 2200L, 8, 9),
                    TimedWord(2300L, 2800L, 10, 14),
                ),
            ),
            TranscriptSegment(
                startSeconds = 3.0,
                endSeconds = 5.0,
                text = "Другое слово",
                words = listOf(
                    TimedWord(3000L, 3300L, 0, 6),
                    TimedWord(3500L, 4000L, 7, 12),
                ),
            ),
        ),
    )

    private fun editedDraft(): Edit {
        val first = original.segments[0]
        val second = original.segments[1]
        val firstText = "Да, да, в шесть"
        val secondText = "Другое третье"
        return Edit(
            original = original,
            changes = mapOf(
                0 to first.copy(
                    text = firstText,
                    words = WordEditMapper.preserveTimingsOnEdit(first.text, firstText, first.words),
                ),
                1 to second.copy(
                    text = secondText,
                    words = WordEditMapper.preserveTimingsOnEdit(second.text, secondText, second.words),
                ),
            ),
        )
    }

    @Test
    fun mappedWordAfterEditKeepsItsTiming() {
        val target = editorPlaybackTarget(editedDraft(), EditorCursor(0, 5))
        assertEquals(PlaybackTarget(900L, TargetLevel.WORD, 0, 1), target)
    }

    @Test
    fun cursorImmediatelyAfterMappedWordSelectsThatWord() {
        val target = editorPlaybackTarget(editedDraft(), EditorCursor(0, 7))
        assertEquals(PlaybackTarget(900L, TargetLevel.WORD, 0, 1), target)
    }

    @Test
    fun editedWordWithoutMappingFallsBackToItsSegmentStart() {
        val draft = editedDraft()
        // «шесть» вставлено вместо «пять»: надёжной метки у него нет.
        assertEquals(PlaybackTarget(300L, TargetLevel.SEGMENT, 0, null), editorPlaybackTarget(draft, EditorCursor(0, 11)))
        // «третье» заменено внутри второго фрагмента: звучит именно он, а не соседний.
        assertEquals(PlaybackTarget(3000L, TargetLevel.SEGMENT, 1, null), editorPlaybackTarget(draft, EditorCursor(1, 9)))
    }

    @Test
    fun leadingWhitespaceInEditedTextKeepsCursorAlignedWithMappedWords() {
        val source = original.segments[0]
        val rawText = "  Да, да, в шесть"
        val row = source.copy(
            text = rawText,
            words = WordEditMapper.preserveTimingsOnEdit(source.text, rawText.trim(), source.words),
        )
        val draft = Edit(original, changes = mapOf(0 to row))
        // Смещение 7 в строке с двумя ведущими пробелами соответствует второму «да,».
        assertEquals(PlaybackTarget(900L, TargetLevel.WORD, 0, 1), editorPlaybackTarget(draft, EditorCursor(0, 7)))
        assertEquals(PlaybackTarget(300L, TargetLevel.SEGMENT, 0, null), editorPlaybackTarget(draft, EditorCursor(0, 13)))
    }

    @Test
    fun missingCursorStartsFromFirstSegment() {
        assertEquals(PlaybackTarget(300L, TargetLevel.SEGMENT, 0, null), editorPlaybackTarget(editedDraft(), null))
        assertNull(editorPlaybackTarget(Edit(original.copy(segments = emptyList())), null))
    }
}
