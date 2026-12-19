package dev.dubr1k.gigaam.recording

import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.RecordingException
import dev.dubr1k.gigaam.core.media.WavFileWriter
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

/**
 * A journal entry points to the original audio, never to a transcript or a temporary copy.
 * [durationSeconds] is read once from the WAV header when listing, so the UI never touches the file.
 */
data class SavedRecording(val file: File, val savedAtMillis: Long, val durationSeconds: Double? = null)

class RecordingStore(private val directory: File, private val cacheDirectory: File) {
    // Drafts stay outside the journal (and the FileProvider's recordings path), even after a crash.
    fun newDraft(): File = File.createTempFile("recording-", ".part", cacheDirectory)

    /** Вызывается до первого старта микрофона в новом процессе. Возвращает восстановленные WAV. */
    fun recoverDrafts(): List<File> {
        val recovered = mutableListOf<File>()
        cacheDirectory.listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith("recording-") && it.extension == "part"
        }.forEach { draft ->
            runCatching {
                val bytes = (draft.length() - WavFileWriter.HEADER_SIZE) and -2L
                if (bytes <= 0) {
                    draft.delete()
                    return@runCatching
                }
                val stamp = RecordingViewModel.stamp(draft.lastModified())
                RandomAccessFile(draft, "rw").use { wav ->
                    check(wav.readInt() == 0x52494646)
                    wav.seek(36)
                    check(wav.readInt() == 0x64617461)
                    wav.setLength(bytes + WavFileWriter.HEADER_SIZE)
                    wav.seek(4)
                    wav.writeInt(Integer.reverseBytes((bytes + 36).toInt()))
                    wav.seek(40)
                    wav.writeInt(Integer.reverseBytes(bytes.toInt()))
                }
                recovered += save(draft, "$stamp.wav")
            }
        }
        return recovered
    }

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
        .map { SavedRecording(it, it.lastModified(), wavDurationSeconds(it)) }
        .sortedWith(compareByDescending<SavedRecording> { it.savedAtMillis }.thenByDescending { it.file.name })
        .toList()
}

/** Duration from the header's byte rate; null for anything that does not look like our WAV. */
internal fun wavDurationSeconds(file: File): Double? = try {
    RandomAccessFile(file, "r").use { wav ->
        val header = ByteArray(WavFileWriter.HEADER_SIZE)
        wav.readFully(header)
        val byteRate = ByteBuffer.wrap(header, 28, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (byteRate <= 0) null else (wav.length() - WavFileWriter.HEADER_SIZE).toDouble() / byteRate
    }
} catch (_: IOException) {
    null
}
