package dev.dubr1k.gigaam

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.ui.transcriptShareChooser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptShareTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @org.junit.Before
    fun attachProviderForCurrentSandbox() {
        checkNotNull(context.contentResolver.acquireContentProviderClient("${context.packageName}.fileprovider")).close()
    }

    private fun sendIntent(text: String, speaker: String? = null): Intent {
        val transcript = Transcript(listOf(TranscriptSegment(0.0, 1.0, text, speaker)), 1.0)
        val chooser = transcriptShareChooser(context, "meeting.mp4", transcript)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        return send
    }

    @Test
    fun shortTextIsSharedInlineWithActualSpeaker() {
        val send = sendIntent("Реплика.", speaker = "A")
        assertEquals("A: Реплика.", send.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
    }

    @Test
    fun largeSameNamedResultsShareDistinctReadableFilesRatherThanInlineText() {
        val original = "Реплика. ".repeat(75_000).trimEnd()
        val first = sendIntent(original)
        val second = sendIntent("$original Финиш.")
        val uri = requireNotNull(first.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertNotEquals(uri, second.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("content", uri.scheme)
        assertEquals(uri, first.clipData!!.getItemAt(0).uri)
        assertTrue(first.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(first.hasExtra(Intent.EXTRA_TEXT))
        val received = requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }
        assertEquals(original, received)
    }
}
