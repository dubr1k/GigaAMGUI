package dev.dubr1k.gigaam.recording

import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.RecordingException
import dev.dubr1k.gigaam.core.media.WavFileWriter
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

/** A journal entry points to the original audio, never to a transcript or a temporary copy. */
data class SavedRecording(val file: File, val savedAtMillis: Long)

class RecordingStore(private val directory: File, private val cacheDirectory: File) {
    // Drafts stay outside the journal (and the FileProvider's recordings path), even after a crash.
    fun newDraft(): File = File.createTempFile("recording-", ".part", cacheDirectory)

    fun save(draft: File, name: String): File {
        if (draft.length() <= WavFileWriter.HEADER_SIZE) throw RecordingException(R.string.recording_empty_audio)
        Files.createDirectories(directory.toPath())
        val stem = name.removeSuffix(".wav")
        var number = 1
        while (true) {
            val file = File(directory, if (number == 1) name else "$stem ($number).wav")
            try {
                // No REPLACE_EXISTING: a second recording in the same second must not overwrite the first.
                Files.move(draft.toPath(), file.toPath())
                return file
            } catch (_: FileAlreadyExistsException) {
                number++
            }
        }
    }

    /** Only journal WAVs are removable. Never follow a caller-supplied path outside the library. */
    fun delete(entry: SavedRecording): Boolean {
        val file = entry.file
        return file.parentFile == directory && file.extension.equals("wav", ignoreCase = true) &&
            file.isFile && file.lastModified() == entry.savedAtMillis && file.delete()
    }

    // Previous versions already wrote their completed WAVs here. No migration or parallel index needed.
    fun list(): List<SavedRecording> = directory.listFiles().orEmpty().asSequence()
        .filter { it.isFile && it.extension.equals("wav", ignoreCase = true) && it.length() > WavFileWriter.HEADER_SIZE }
        .map { SavedRecording(it, it.lastModified()) }
        .sortedWith(compareByDescending<SavedRecording> { it.savedAtMillis }.thenByDescending { it.file.name })
        .toList()
}
