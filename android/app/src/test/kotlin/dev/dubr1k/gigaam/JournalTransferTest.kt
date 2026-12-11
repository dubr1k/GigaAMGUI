package dev.dubr1k.gigaam

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.share.stagedTextFile
import dev.dubr1k.gigaam.recording.SavedRecording
import dev.dubr1k.gigaam.share.JournalArchive
import dev.dubr1k.gigaam.ui.JournalAction
import dev.dubr1k.gigaam.ui.JournalSelection
import dev.dubr1k.gigaam.ui.JournalTransferController
import dev.dubr1k.gigaam.ui.JournalTransferEvent
import dev.dubr1k.gigaam.ui.journalArchiveRequests
import dev.dubr1k.gigaam.ui.journalShareChooser
import dev.dubr1k.gigaam.ui.writeJournalArchive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JournalTransferTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun attachProvider() {
        checkNotNull(context.contentResolver.acquireContentProviderClient("${context.packageName}.fileprovider")).close()
    }

    private fun saved(name: String, bytes: ByteArray, directory: File = File(context.filesDir, "recordings")): SavedRecording {
        directory.mkdirs()
        val file = File(directory, name)
        file.writeBytes(bytes)
        return SavedRecording(file, file.lastModified())
    }

    private fun record(name: String, speaker: String, text: String): HistoryRecord = HistoryRecord(
        id = name + speaker,
        fileName = name,
        createdAtMillis = 1,
        durationSeconds = 1.0,
        segments = listOf(TranscriptSegment(0.0, 1.0, text, speaker)),
    )

    private fun send(chooser: Intent): Intent {
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        return requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }

    private fun zipEntries(file: File): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(file.inputStream()).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                entries[entry.name] = stream.readBytes()
                stream.closeEntry()
            }
        }
        return entries
    }

    @Test
    fun zipStreamsAudioAndKeepsDuplicateNamesFlatAndDistinct() {
        val a = saved("voice.wav", byteArrayOf(0, -1, 42), File(context.cacheDir, "archive-source-a"))
        val b = saved("voice.wav", byteArrayOf(13, 10), File(context.cacheDir, "archive-source-b"))
        val selection = JournalSelection.Audio(listOf(a, b))
        val output = File.createTempFile("journal-test-", ".zip", context.cacheDir)
        writeJournalArchive(context, Uri.fromFile(output), selection)
        val entries = zipEntries(output)
        assertEquals(setOf("voice.wav", "voice (2).wav"), entries.keys)
        assertArrayEquals(byteArrayOf(0, -1, 42), entries["voice.wav"])
        assertArrayEquals(byteArrayOf(13, 10), entries["voice (2).wav"])
    }

    @Test
    fun archiveEntryNamesCannotEscapeOrCollideAfterFlattening() {
        val requests = journalArchiveRequests(JournalSelection.Text(listOf(
            record("folder/../VOICE.wav", "A", "Первая"),
            record("\\other\\VOICE.wav", "B", "Вторая"),
            record("....txt", "C", "Третья"),
            record("", "D", "Четвёртая"),
            record("CON.txt", "E", "Пятая"),
        )))
        val names = JournalArchive.plan(requests).map { it.name }
        assertEquals(
            listOf("VOICE.txt", "VOICE (2).txt", "transcript.txt", "transcript (2).txt", "_CON.txt"),
            names,
        )
        assertTrue(names.all { '/' !in it && '\\' !in it && !it.startsWith('.') })
    }

    @Test
    fun zippedTranscriptsAreUtf8AndPreserveActualSpeakerLabels() {
        val selection = JournalSelection.Text(listOf(record("talk.wav", "Собеседник 2", "Привет, мир")))
        val output = File.createTempFile("journal-test-", ".zip", context.cacheDir)
        writeJournalArchive(context, Uri.fromFile(output), selection)
        val entries = zipEntries(output)
        assertEquals(setOf("talk.txt"), entries.keys)
        assertEquals("Собеседник 2: Привет, мир", entries.getValue("talk.txt").toString(Charsets.UTF_8))
    }

    @Test
    fun multipleAudioSharesReadOnlyContentUrisForEveryItem() {
        val first = byteArrayOf(1, 2, 3)
        val second = byteArrayOf(9, 8, 7)
        val selection = JournalSelection.Audio(listOf(saved("a.wav", first), saved("b.wav", second)))
        val chooser = journalShareChooser(context, selection)
        val intent = send(chooser)
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(2, chooser.clipData!!.itemCount)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals("audio/wav", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val streams = requireNotNull(intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(2, streams.size)
        assertEquals(2, intent.clipData!!.itemCount)
        streams.forEachIndexed { index, uri ->
            assertEquals("content", uri.scheme)
            assertEquals(uri, intent.clipData!!.getItemAt(index).uri)
            val received = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
            assertArrayEquals(if (index == 0) first else second, received)
        }
    }

    @Test
    fun multipleTextSharesUniqueReadableUtf8FilesNotInlineText() {
        val selection = JournalSelection.Text(listOf(
            record("same.mp3", "A", "Привет"), record("same.mp3", "Б", "Пока"),
        ))
        val chooser = journalShareChooser(context, selection)
        val intent = send(chooser)
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(2, chooser.clipData!!.itemCount)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals("text/plain", intent.type)
        assertFalse(intent.hasExtra(Intent.EXTRA_TEXT))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uris = requireNotNull(intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertNotEquals(uris[0], uris[1])
        assertEquals(2, intent.clipData!!.itemCount)
        assertEquals("A: Привет", requireNotNull(context.contentResolver.openInputStream(uris[0])).bufferedReader(Charsets.UTF_8).use { it.readText() })
        assertEquals("Б: Пока", requireNotNull(context.contentResolver.openInputStream(uris[1])).bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    @Test
    fun stagedTextUsesUniqueCacheFilesAndExpiresOldCopies() {
        val old = stagedTextFile(context, "old")
        val expiredAt = System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L
        assertTrue(old.setLastModified(expiredAt))
        val first = stagedTextFile(context, "новый")
        val second = stagedTextFile(context, "ещё один")
        assertFalse(old.exists())
        assertNotEquals(first, second)
        assertEquals("новый", first.readText(Charsets.UTF_8))
        assertEquals("ещё один", second.readText(Charsets.UTF_8))
    }

    @Test
    fun singleAudioSendsOneContentUriAndSingleTextUsesExistingInlineChooser() {
        val oneAudio = send(journalShareChooser(context, JournalSelection.Audio(listOf(saved("one.wav", byteArrayOf(5))))))
        assertEquals(Intent.ACTION_SEND, oneAudio.action)
        assertEquals("audio/wav", oneAudio.type)
        assertTrue(oneAudio.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val audioUri = requireNotNull(oneAudio.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("content", audioUri.scheme)
        assertArrayEquals(byteArrayOf(5), requireNotNull(context.contentResolver.openInputStream(audioUri)).use { it.readBytes() })

        val oneText = send(journalShareChooser(context, JournalSelection.Text(listOf(record("one.wav", "A", "Раз")))))
        assertEquals(Intent.ACTION_SEND, oneText.action)
        assertEquals("A: Раз", oneText.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun cancelPickerDoesNotCreateAnArchiveOrClaimSuccess() = runBlocking {
        val controller = JournalTransferController(context, this)
        controller.onAction(JournalAction.SAVE_ZIP, JournalSelection.Audio(listOf(saved("cancel.wav", byteArrayOf(1)))))
        assertTrue(withTimeout(1_000) { controller.events.first() } is JournalTransferEvent.CreateArchive)
        controller.onDestination(null)
        assertEquals(null, withTimeoutOrNull(100) { controller.events.first() })

        // The controller can accept another Save request after cancellation.
        controller.onAction(JournalAction.SAVE_ZIP, JournalSelection.Text(listOf(record("next", "A", "ok"))))
        assertTrue(withTimeout(1_000) { controller.events.first() } is JournalTransferEvent.CreateArchive)
    }

    @Test
    fun shareZipUsesPrivateCacheAndGrantsReadAccessWithoutOpeningPicker() = runBlocking {
        val directory = File(context.cacheDir, "shared_archives").apply { mkdirs() }
        val stale = File(directory, "expired-test.zip").apply { writeBytes(byteArrayOf(1)) }
        assertTrue(stale.setLastModified(System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L))
        val controller = JournalTransferController(context, this)
        controller.onAction(JournalAction.SHARE_ZIP, JournalSelection.Text(listOf(record("memo", "A", "Готово"))))
        val share = withTimeout(5_000) { controller.events.first() } as JournalTransferEvent.Share
        assertFalse(stale.exists())
        assertTrue(share.chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val intent = send(share.chooser)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/zip", intent.type)
        val uri = requireNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("content", uri.scheme)
        assertTrue(uri.path!!.contains("archives/"))
        assertEquals(uri, share.chooser.clipData!!.getItemAt(0).uri)
        assertEquals(uri, intent.clipData!!.getItemAt(0).uri)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(
            "A: Готово",
            ZipInputStream(requireNotNull(context.contentResolver.openInputStream(uri))).use { zip ->
                assertEquals("memo.txt", zip.nextEntry.name)
                zip.readBytes().toString(Charsets.UTF_8)
            },
        )
    }

    @Test
    fun failedSecondEntryDoesNotLeavePartialArchiveAsSaved() = runBlocking {
        val valid = saved("first.wav", byteArrayOf(1, 2, 3))
        val missing = SavedRecording(File(context.filesDir, "recordings/no-such-audio.wav"), 1)
        val directory = File(context.cacheDir, "shared_archives").apply { mkdirs() }
        val output = File.createTempFile("journal-partial-", ".zip", directory)
        val controller = JournalTransferController(context, this)
        controller.onAction(JournalAction.SAVE_ZIP, JournalSelection.Audio(listOf(valid, missing)))
        assertTrue(withTimeout(1_000) { controller.events.first() } is JournalTransferEvent.CreateArchive)
        controller.onDestination(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", output))
        assertEquals(
            JournalTransferEvent.Notice(R.string.journal_transfer_archive_failed),
            withTimeout(5_000) { controller.events.first() },
        )
        assertTrue(!output.exists() || output.length() == 0L)
    }

    @Test
    fun failedShareZipDeletesItsPartlyWrittenCacheFile() = runBlocking {
        val directory = File(context.cacheDir, "shared_archives").apply { mkdirs() }
        val before = directory.listFiles().orEmpty().map { it.name }.toSet()
        val valid = saved("first.wav", byteArrayOf(1, 2, 3))
        val missing = SavedRecording(File(context.filesDir, "recordings/no-such-share.wav"), 1)
        val controller = JournalTransferController(context, this)
        controller.onAction(JournalAction.SHARE_ZIP, JournalSelection.Audio(listOf(valid, missing)))
        assertEquals(
            JournalTransferEvent.Notice(R.string.journal_transfer_archive_failed),
            withTimeout(5_000) { controller.events.first() },
        )
        assertEquals(before, directory.listFiles().orEmpty().map { it.name }.toSet())
    }

    @Test
    fun saveZipWritesToPickerDocumentThenReportsSuccess() = runBlocking {
        val output = File.createTempFile("journal-save-", ".zip", context.cacheDir)
        val controller = JournalTransferController(context, this)
        controller.onAction(JournalAction.SAVE_ZIP, JournalSelection.Text(listOf(record("saved.wav", "A", "Текст"))))
        assertTrue(withTimeout(1_000) { controller.events.first() } is JournalTransferEvent.CreateArchive)
        controller.onDestination(Uri.fromFile(output))
        assertEquals(
            JournalTransferEvent.Notice(R.string.journal_transfer_saved),
            withTimeout(5_000) { controller.events.first() },
        )
        assertEquals("A: Текст", zipEntries(output).getValue("saved.txt").toString(Charsets.UTF_8))
    }

    @Test
    fun failedOutputIsNeverReportedAsSaved() = runBlocking {
        val controller = JournalTransferController(context, this)
        controller.onAction(JournalAction.SAVE_ZIP, JournalSelection.Audio(listOf(saved("missing.wav", byteArrayOf(1)))))
        assertTrue(withTimeout(1_000) { controller.events.first() } is JournalTransferEvent.CreateArchive)
        controller.onDestination(Uri.parse("content://invalid.archive.provider/missing"))
        assertEquals(
            JournalTransferEvent.Notice(R.string.journal_transfer_archive_failed),
            withTimeout(5_000) { controller.events.first() },
        )
    }
}
