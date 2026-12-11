package dev.dubr1k.gigaam.ui

import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.transcription.TranscriptionState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Системный жест и стрелка обязаны вести себя одинаково: логика одна, поэтому
 * проверяется отдельно от вёрстки.
 */
class BackActionTest {

    private val done = TranscriptionState.Done(
        fileName = "a.wav",
        modelLabel = "GigaAM v3 (CTC)",
        transcript = Transcript(segments = emptyList(), durationSeconds = 0.0),
    )

    @Test
    fun modelsScreenClosesFirst() {
        assertEquals(
            BackAction.CloseModels,
            backAction(modelsOpen = true, recording = RecordingState.Idle, opened = false, state = TranscriptionState.Empty),
        )
    }

    @Test
    fun recordingIsCancelledBeforeEverythingElse() {
        assertEquals(
            BackAction.CancelRecording,
            backAction(
                modelsOpen = false,
                recording = RecordingState.Recording("rec.wav", 3.0, 0.1f),
                opened = true,
                state = done,
            ),
        )
    }

    @Test
    fun openedRecordCloses() {
        assertEquals(
            BackAction.CloseRecord,
            backAction(modelsOpen = false, recording = RecordingState.Idle, opened = true, state = done),
        )
    }

    @Test
    fun resultReturnsToJournal() {
        assertEquals(
            BackAction.ResetTranscription,
            backAction(modelsOpen = false, recording = RecordingState.Idle, opened = false, state = done),
        )
    }

    @Test
    fun failureAndProgressAlsoReturnToJournal() {
        val failed = TranscriptionState.Failed("a.wav", "сломалось")
        val transcribing = TranscriptionState.Transcribing("a.wav", 10.0, 1.0, "GigaAM v3 (CTC)")
        val decoding = TranscriptionState.Decoding("a.wav", "GigaAM v3 (CTC)")

        listOf(failed, transcribing, decoding).forEach { state ->
            assertEquals(
                "состояние $state должно возвращать в журнал",
                BackAction.ResetTranscription,
                backAction(modelsOpen = false, recording = RecordingState.Idle, opened = false, state = state),
            )
        }
    }

    @Test
    fun mainScreenHandsBackToSystem() {
        assertEquals(
            BackAction.Exit,
            backAction(modelsOpen = false, recording = RecordingState.Idle, opened = false, state = TranscriptionState.Empty),
        )
    }

    @Test
    fun recordingErrorAlsoCancels() {
        assertEquals(
            BackAction.CancelRecording,
            backAction(
                modelsOpen = false,
                recording = RecordingState.Failed("нет микрофона"),
                opened = false,
                state = TranscriptionState.Empty,
            ),
        )
    }
}
