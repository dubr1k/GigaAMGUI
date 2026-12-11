package dev.dubr1k.gigaam.ui

import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.recording.SavedRecording

/** Snapshot of one tab at the moment the user chooses an action. */
sealed interface JournalSelection {
    data class Audio(val entries: List<SavedRecording>) : JournalSelection
    data class Text(val entries: List<HistoryRecord>) : JournalSelection
}

enum class JournalAction { SHARE, SHARE_ZIP, SAVE_ZIP, DELETE, TRANSCRIBE }
