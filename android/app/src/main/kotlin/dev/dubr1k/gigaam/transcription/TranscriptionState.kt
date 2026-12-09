package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.asr.Transcript

/** Состояние единственной задачи на экране. */
sealed interface TranscriptionState {

    /** Ничего не выбрано. */
    data object Empty : TranscriptionState

    data class Decoding(val fileName: String) : TranscriptionState

    data class Transcribing(
        val fileName: String,
        val durationSeconds: Double,
        val processedSeconds: Double,
    ) : TranscriptionState {
        val progress: Float
            get() = if (durationSeconds <= 0.0) 0f else (processedSeconds / durationSeconds).toFloat().coerceIn(0f, 1f)
    }

    data class Done(val fileName: String, val transcript: Transcript) : TranscriptionState

    data class Failed(val fileName: String, val message: String) : TranscriptionState
}
