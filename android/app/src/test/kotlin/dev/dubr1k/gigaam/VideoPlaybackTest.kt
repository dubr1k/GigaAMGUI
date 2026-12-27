@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.dubr1k.gigaam

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.ResolvedPlaybackSource
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.TranscriptRange
import dev.dubr1k.gigaam.audio.VideoClip
import dev.dubr1k.gigaam.audio.save
import dev.dubr1k.gigaam.audio.transcriptTracks
import dev.dubr1k.gigaam.audio.videoAspect
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.text.LocalizedError
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.PLAYBACK_RELINK_TAG
import dev.dubr1k.gigaam.ui.TRANSCRIPT_LIST_TAG
import dev.dubr1k.gigaam.ui.TranscriptPlaybackSession
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h720dp-xhdpi")
class VideoPlaybackTest {
    @get:Rule val compose = createComposeRule()
    private val engine = TranscriptPlaybackTest.FakePlaybackEngine()
    private val controller = TranscriptPlayerController(engine)
    private val entry = PlaybackSourceEntry("meeting", contentUri = "content://docs/meeting.mp4", audioTrackIndex = 2)
    private val uri = Uri.parse(entry.contentUri)
    private var opened by mutableStateOf(true)

    private fun openVideo() {
        val transcript = Transcript(
            segments = listOf(TranscriptSegment(0.0, 3.0, "One two three", words = listOf(
                TimedWord(0, 550, 0, 3), TimedWord(650, 1290, 4, 7), TimedWord(1290, 2450, 8, 13),
            ))),
            durationSeconds = 3.0,
        )
        val session = TranscriptPlaybackSession(controller, entry.recordId, { ResolvedPlaybackSource.ContentDocument(entry, uri) })
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                if (opened) GigaAmApp(
                    state = TranscriptionState.Done("meeting.mp4", transcript, "v3", 1),
                    records = emptyList(), opened = null, onPickFile = {}, onOpenRecord = {},
                    onDeleteRecord = {}, onExport = {}, onCloseRecord = {}, onReset = {},
                    playbackSession = session, onBlockTap = controller::onBlockTap,
                    onTogglePlayPause = controller::togglePlayPause, onSeekTo = controller::seekTo,
                    onCycleSpeed = controller::cycleSpeed, onManualScroll = controller::onManualScroll,
                    onReturnToPlayback = controller::returnToPlayback, onRelinkSource = {},
                )
            }
        }
        compose.waitUntil(5000) { controller.state.value.sourceAvailable }
        node("video-mode").assertDoesNotExist()
        compose.runOnIdle { engine.currentListener!!.onVideoTrack(16f / 9f, false) }
        node("video-frame").assertIsDisplayed()
        assertNotNull(engine.output)
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun bounds(tag: String) = node(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun resizingSwitchingAndClosingPreserveTheSelectionWithoutOpeningAnotherPlayer() {
        openVideo()
        val frame = bounds("video-frame")
        assertTrue(frame.bottom <= bounds(TRANSCRIPT_LIST_TAG).top)
        node("video-resize").performClick()
        assertTrue(bounds("video-frame").height < frame.height)
        val block = node("transcript-block-0")
        block.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(4, 7, false)) }
        node("save-video-clip").assertIsDisplayed()
        node("play-selection").performClick()
        compose.waitForIdle()
        assertEquals(650L, engine.lastSeekMs)
        assertEquals(1290L, engine.end)
        val originalHeight = bounds(TRANSCRIPT_LIST_TAG).height
        node("video-audio-only").performClick()
        node("video-frame").assertDoesNotExist()
        assertNull(engine.output)
        assertTrue(bounds(TRANSCRIPT_LIST_TAG).height > originalHeight)
        assertTrue(engine.isPlaying)
        node("video-mode").performClick()
        node("video-fullscreen").performClick()
        assertTrue(bounds("video-frame").height > frame.height)
        compose.onNodeWithText("Return to transcript").performClick()
        node("play-selection").assertIsDisplayed()
        assertEquals(TextRange(4, 7), block.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        assertEquals(1, engine.calls.count { it.startsWith("open(") })
        assertEquals(2, engine.openedTrack)
        compose.runOnIdle { engine.currentListener!!.onPosition(1310) }
        assertFalse(engine.isPlaying)
        assertEquals(ActivePosition(0, 1), controller.state.value.activePosition)
        node("video-frame").performClick()
        compose.runOnIdle { opened = false }
        compose.waitForIdle()
        assertFalse(engine.isPlaying)
        assertNull(engine.openedUri)
        assertNull(engine.output)
    }

    @Test
    @Config(qualifiers = "en-rUS-w720dp-h360dp-land-xhdpi")
    fun landscapePutsTranscriptBesideVideoAndScrubsWithoutResuming() {
        openVideo()
        val frame = bounds("video-frame")
        val text = bounds(TRANSCRIPT_LIST_TAG)
        assertTrue(frame.right <= text.left)
        assertTrue(frame.bottom <= bounds("video-mode").top)
        assertTrue(text.bottom <= bounds("playback-seek").top)
        node("playback-seek").performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1600f)) }
        compose.waitForIdle()
        assertFalse(engine.isPlaying)
        assertEquals(ActivePosition(0, 2), controller.state.value.activePosition)
        assertEquals(1600L, engine.lastSeekMs)
        compose.runOnIdle { engine.currentListener!!.onError("Source removed") }
        node("video-mode").assertDoesNotExist()
        node("video-frame").assertDoesNotExist()
        node(PLAYBACK_RELINK_TAG).assertIsDisplayed()
        node("transcript-block-0").assertIsDisplayed()
    }

    @Test
    fun selectExactAudioGroupAndIgnoreAttachedArtworkAndTrickPlay() {
        fun group(id: String, mime: String, flags: Int = 0) = TrackGroup(id,
            Format.Builder().setSampleMimeType(mime).setRoleFlags(flags).build())
        val english = group("en", MimeTypes.AUDIO_AAC)
        val russian = group("ru", MimeTypes.AUDIO_AAC)
        val movie = group("clip", MimeTypes.VIDEO_H264)
        val image = group("art", MimeTypes.IMAGE_JPEG)
        val thumbnail = group("preview", MimeTypes.VIDEO_H264, C.ROLE_FLAG_TRICK_PLAY)
        val groups = TrackGroupArray(english, image, thumbnail, russian, movie)
        assertEquals(TrackGroupArray(russian, movie), transcriptTracks(groups, 2))
        assertEquals(TrackGroupArray.EMPTY, transcriptTracks(groups, 3))
        assertEquals(TrackGroupArray(english), transcriptTracks(TrackGroupArray(image, english, thumbnail), 1))
        assertEquals(9f / 16f, videoAspect(1920, 1080, 1f, 90), 0.0001f)
    }

    @Test
    fun clipCannotOverwriteOriginalDocument() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val clip = VideoClip(uri, 2, TranscriptRange(650, 1290))
        val error = assertThrows(LocalizedError::class.java) {
            clip.save(context.contentResolver, File(context.cacheDir, "prepared.mp4"), uri)
        }
        assertEquals(R.string.video_clip_exists, error.messageRes)
    }
}
