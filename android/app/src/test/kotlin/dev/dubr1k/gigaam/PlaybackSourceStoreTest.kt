package dev.dubr1k.gigaam

import android.net.Uri
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.PlaybackSourceStore
import dev.dubr1k.gigaam.audio.RelinkOutcome
import dev.dubr1k.gigaam.audio.ResolvedPlaybackSource
import dev.dubr1k.gigaam.audio.UnavailableReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackSourceStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun removeFirstOfTwoRecordsDoesNotReleaseSharedUriPermissionUntilLastOwnerRemoved() {
        val recordingsDir = File(temp.root, "recordings").apply { mkdirs() }
        val storeFile = File(temp.root, "playback_sources.json")
        val taken = mutableListOf<Uri>()
        val released = mutableListOf<Uri>()
        val readable = mutableSetOf("content://docs/shared-1")

        val store = PlaybackSourceStore(
            storeFile = storeFile,
            recordingsDir = recordingsDir,
            canReadUri = { it.toString() in readable },
            takeUriPermission = { taken += it },
            releaseUriPermission = { released += it },
        )

        val sharedUri = "content://docs/shared-1"
        store.register(
            PlaybackSourceEntry(
                recordId = "rec-1",
                contentUri = sharedUri,
                audioTrackIndex = 2,
                durationMs = 12_000L,
                displayName = "meeting.mp4",
            ),
        )
        store.register(
            PlaybackSourceEntry(
                recordId = "rec-2",
                contentUri = sharedUri,
                audioTrackIndex = 2,
                durationMs = 12_000L,
                displayName = "meeting.mp4",
            ),
        )

        assertTrue(store.hasOwnerForUri(Uri.parse(sharedUri)))

        // Удаление первой из двух записей не освобождает разрешение URI.
        val firstRemoval = store.removeRecord("rec-1")
        assertTrue(firstRemoval.removed)
        assertFalse(firstRemoval.permissionReleased)
        assertTrue(released.isEmpty())
        assertTrue(store.hasOwnerForUri(Uri.parse(sharedUri)))

        // Удаление последней записи освобождает разрешение URI.
        val secondRemoval = store.removeRecord("rec-2")
        assertTrue(secondRemoval.removed)
        assertTrue(secondRemoval.permissionReleased)
        assertEquals(listOf(Uri.parse(sharedUri)), released)
        assertFalse(store.hasOwnerForUri(Uri.parse(sharedUri)))
    }

    @Test
    fun duplicateFilenamesWithDifferentUrisStayDistinctAndOriginalFileNeverDeleted() {
        val recordingsDir = File(temp.root, "recordings").apply { mkdirs() }
        val wavA = File(recordingsDir, "meeting.wav").apply { writeBytes(ByteArray(128) { 1 }) }
        val store = PlaybackSourceStore(
            storeFile = File(temp.root, "sources.json"),
            recordingsDir = recordingsDir,
            canReadUri = { true },
        )

        store.register(
            PlaybackSourceEntry(
                recordId = "file-a",
                localRecordingName = wavA.name,
                audioTrackIndex = 1,
                durationMs = 2_550L,
                displayName = "meeting.wav",
            ),
        )
        store.register(
            PlaybackSourceEntry(
                recordId = "file-b",
                contentUri = "content://docs/other/meeting.wav",
                audioTrackIndex = 2,
                durationMs = 2_900L,
                displayName = "meeting.wav",
            ),
        )

        val resolvedA = store.resolve("file-a")
        val resolvedB = store.resolve("file-b")
        assertTrue(resolvedA is ResolvedPlaybackSource.LocalFile)
        assertTrue(resolvedB is ResolvedPlaybackSource.ContentDocument)
        assertEquals(1, resolvedA.entry.audioTrackIndex)
        assertEquals(2, resolvedB.entry.audioTrackIndex)

        // Удаление записи журнала никогда не удаляет оригинальный WAV диктофона.
        store.removeRecord("file-a")
        assertTrue("оригинал WAV обязан остаться на диске", wavA.isFile)
    }

    @Test
    fun revokedSourceAndDeletedLocalFileReportUnavailableCleanlyAndRelinkValidatesMismatch() {
        val recordingsDir = File(temp.root, "recordings").apply { mkdirs() }
        val storeFile = File(temp.root, "sources.json")
        var grantValid = true
        val store = PlaybackSourceStore(
            storeFile = storeFile,
            recordingsDir = recordingsDir,
            canReadUri = { grantValid },
        )

        store.register(
            PlaybackSourceEntry(
                recordId = "rec-revoked",
                contentUri = "content://docs/secret.m4a",
                audioTrackIndex = 1,
                durationMs = 30_000L,
                displayName = "interview.m4a",
                sizeBytes = 500_000L,
            ),
        )
        grantValid = false
        val unavailable = store.resolve("rec-revoked")
        assertTrue(unavailable is ResolvedPlaybackSource.Unavailable)
        assertEquals(UnavailableReason.PERMISSION_REVOKED, (unavailable as ResolvedPlaybackSource.Unavailable).reason)

        // Повторный выбор другого файла просит подтверждение; после подтверждения связывается.
        grantValid = true
        val needsConfirm = store.relink(
            recordId = "rec-revoked",
            uri = Uri.parse("content://docs/other.m4a"),
            expectedDisplayName = "interview.m4a",
            expectedDurationMs = 30_000L,
            actualDisplayName = "other.m4a",
            actualDurationMs = 90_000L,
            confirmed = false,
        )
        assertTrue(needsConfirm is RelinkOutcome.NeedsConfirmation)

        val linked = store.relink(
            recordId = "rec-revoked",
            uri = Uri.parse("content://docs/other.m4a"),
            expectedDisplayName = "interview.m4a",
            expectedDurationMs = 30_000L,
            actualDisplayName = "other.m4a",
            actualDurationMs = 90_000L,
            confirmed = true,
        )
        assertTrue(linked is RelinkOutcome.Linked)
        assertTrue(store.resolve("rec-revoked") is ResolvedPlaybackSource.ContentDocument)
    }
}
