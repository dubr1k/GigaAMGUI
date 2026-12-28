package dev.dubr1k.gigaam.recording

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.media.MediaFormatException
import dev.dubr1k.gigaam.share.shareFileIntent
import dev.dubr1k.gigaam.transcription.QueuedFile
import dev.dubr1k.gigaam.transcription.TranscriptionEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingShareTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @org.junit.Before
    fun attachProviderForCurrentSandbox() {
        // Robolectric creates a new filesDir for every test; attach the manifest
        // provider as Android does on process startup before asking it for URIs.
        checkNotNull(context.contentResolver.acquireContentProviderClient("${context.packageName}.fileprovider")).close()
    }

    @Test
    fun failedDecodeLeavesTheOriginalInTheJournalAndReadableThroughTheSharedUri() {
        val store = RecordingStore(File(context.filesDir, "recordings"), context.cacheDir)
        val bytes = ByteArray(100) { it.toByte() } // invalid RIFF, but still the user's recording
        val file = store.save(store.newDraft().apply { writeBytes(bytes) }, "record.wav")
        try {
            TranscriptionEngine(context, File(context.filesDir, "models")).use { engine ->
                assertThrows(MediaFormatException::class.java) {
                    engine.decodeWithTrack(QueuedFile(Uri.fromFile(file), file.name, file))
                }
            }
            val row = store.list().single { it.file == file }
            val share = shareFileIntent(context, row.file, "audio/wav")
            val uri = requireNotNull(share.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals("content", uri.scheme)
            assertEquals(uri, share.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, share.flags)
            assertArrayEquals(bytes, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        } finally {
            file.delete()
        }
    }

    @Test
    fun draftAndPrivateSiblingsCannotBeShared() {
        val store = RecordingStore(File(context.filesDir, "recordings"), context.cacheDir)
        val draft = store.newDraft()
        try {
            assertThrows(IllegalArgumentException::class.java) { shareFileIntent(context, draft, "audio/wav") }
            assertThrows(IllegalArgumentException::class.java) {
                shareFileIntent(context, File(context.filesDir, "models/weights"), "application/octet-stream")
            }
        } finally {
            draft.delete()
        }
    }
}
