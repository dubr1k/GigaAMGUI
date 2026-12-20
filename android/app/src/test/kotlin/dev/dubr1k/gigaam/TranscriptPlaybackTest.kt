package dev.dubr1k.gigaam

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.dubr1k.gigaam.audio.PlaybackEngine
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.ResolvedPlaybackSource
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.UnavailableReason
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.diarization.SpeakerAssignment
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.PLAYBACK_BAR_TAG
import dev.dubr1k.gigaam.ui.PLAYBACK_MODE_BADGE_TAG
import dev.dubr1k.gigaam.ui.PLAYBACK_RELINK_TAG
import dev.dubr1k.gigaam.ui.PLAYBACK_RETURN_TAG
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptPlaybackTest {

    @get:Rule
    val compose = createComposeRule()

    private class FakePlaybackEngine : PlaybackEngine {
        var currentListener: PlaybackEngine.Listener? = null
        var openedUri: Uri? = null
        var openedTrack: Int = 0
        var lastSeekMs: Long? = null
        var isPlaying: Boolean = false
        var currentSpeed: Float = 1.0f
        val calls = mutableListOf<String>()

        override fun setListener(listener: PlaybackEngine.Listener?) {
            this.currentListener = listener
        }

        override fun open(uri: Uri, audioTrackIndex: Int, recordId: String) {
            openedUri = uri
            openedTrack = audioTrackIndex
            calls += "open($audioTrackIndex,$recordId)"
        }

        override fun seekTo(positionMs: Long) {
            lastSeekMs = positionMs
            calls += "seek($positionMs)"
        }

        override fun play() {
            isPlaying = true
            calls += "play"
        }

        override fun pause() {
            isPlaying = false
            calls += "pause"
        }

        override fun stopAndDetach() {
            isPlaying = false
            openedUri = null
            calls += "stopAndDetach"
        }

        override fun setSpeed(speed: Float) {
            this.currentSpeed = speed
        }

        override fun release() {
            calls += "release"
        }
    }

    private fun sampleTranscript(): Transcript = Transcript(
        segments = listOf(
            TranscriptSegment(
                startSeconds = 0.3,
                endSeconds = 2.55,
                text = "Да, да, в пять",
                words = listOf(
                    TimedWord(300L, 510L, 0, 2),
                    TimedWord(950L, 1150L, 4, 6),
                    TimedWord(2100L, 2220L, 8, 9),
                    TimedWord(2220L, 2550L, 10, 14),
                ),
            ),
        ),
        durationSeconds = 2.55,
    )

    @Test
    fun searchHighlightsWordFragmentsAndCyclesWithoutEditingText() {
        val transcript = sampleTranscript()
        compose.setContent {
            GigaAmTheme {
                GigaAmApp(
                    state = TranscriptionState.Done("a.wav", transcript, "v3", 1),
                    records = emptyList(), opened = null, onPickFile = {}, onOpenRecord = {},
                    onDeleteRecord = {}, onExport = {}, onCloseRecord = {}, onReset = {},
                )
            }
        }
        fun text() = compose.onNodeWithTag("transcript-block-0").fetchSemanticsNode()
            .config[SemanticsProperties.Text].single()
        fun expect(count: String) {
            compose.waitUntil(5000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText(count)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("find-count").assertTextEquals(count)
        }
        compose.onNodeWithTag("find-open").performClick()
        compose.onNodeWithTag("find-query").performTextReplacement("Д")
        expect("1 / 2")
        val spans = text().spanStyles
        assertEquals(listOf(0 to 1, 4 to 5), spans.map { it.start to it.end })
        assertTrue(spans[0].item.background != spans[1].item.background)
        compose.onNodeWithTag("find-prev").performClick()
        expect("2 / 2")
        assertEquals(spans[0].item.background, text().spanStyles[1].item.background)
        compose.onNodeWithTag("find-next").performClick()
        expect("1 / 2")
        compose.onNodeWithTag("find-query").performTextReplacement(".*")
        expect("0 / 0")
        assertTrue(text().spanStyles.isEmpty())
        compose.onNodeWithTag("find-close").performClick()
        assertEquals("Да, да, в пять", text().text)
    }

    @Test
    fun searchScrollsToDistantMatchesInLongTranscript() {
        val transcript = Transcript(
            segments = List(2000) { i ->
                TranscriptSegment(startSeconds = i.toDouble(), endSeconds = i + 1.0,
                    text = if (i == 0 || i == 1999) "Согласование проекта $i" else "Обсуждение $i")
            },
            durationSeconds = 2000.0,
        )
        compose.setContent {
            GigaAmTheme {
                GigaAmApp(
                    state = TranscriptionState.Done("long.wav", transcript, "v3", 1),
                    records = emptyList(), opened = null, onPickFile = {}, onOpenRecord = {},
                    onDeleteRecord = {}, onExport = {}, onCloseRecord = {}, onReset = {},
                )
            }
        }
        compose.onNodeWithTag("find-open").performClick()
        compose.onNodeWithTag("find-query").performTextReplacement("ГЛАСОВАНИЕ ПРО")
        compose.waitUntil(5000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("1 / 2")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("find-next").performClick()
        compose.onNodeWithTag("transcript-block-1999").assertIsDisplayed()
        compose.onNodeWithTag("find-prev").performClick()
        compose.onNodeWithTag("transcript-block-0").assertIsDisplayed()
    }

    @Test
    fun playSecondDaTargetsTrack2At950MsAndClearsHighlightDuringSilence() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        val entry = PlaybackSourceEntry(
            recordId = "video-1",
            contentUri = "content://docs/two-track.mkv",
            audioTrackIndex = 2,
            durationMs = 2550L,
            displayName = "two-track.mkv",
        )
        val transcript = sampleTranscript()
        controller.attach(
            recordId = "video-1",
            transcript = transcript,
            resolvedSource = ResolvedPlaybackSource.ContentDocument(entry, Uri.parse(entry.contentUri)),
        )

        // Нажатие на второе «да» (UTF-16 смещение 4) с паузы запускает воспроизведение на дорожке 2 с 950 мс.
        val block = SpeakerAssignment.readingBlocks(transcript.segments).single()
        controller.onBlockTap(block, 4)

        assertEquals(2, engine.openedTrack)
        assertEquals(950L, engine.lastSeekMs)
        assertTrue(engine.isPlaying)
        assertEquals(ActivePosition(0, 1), controller.state.value.activePosition)

        // Во время паузы (1150 мс, 1800 мс) подсветка снимается.
        engine.currentListener?.onPosition(1150L)
        assertNull(controller.state.value.activePosition)
        engine.currentListener?.onPosition(1800L)
        assertNull(controller.state.value.activePosition)
        engine.currentListener?.onPosition(2100L)
        assertEquals(ActivePosition(0, 2), controller.state.value.activePosition)

        // Ручная прокрутка выключает слежение; «К воспроизведению» возвращает его.
        controller.onManualScroll()
        assertFalse(controller.state.value.isFollowing)
        controller.returnToPlayback()
        assertTrue(controller.state.value.isFollowing)

        // Смена результата на недоступный источник сначала останавливает прежний плеер.
        controller.attach(
            recordId = "revoked-2",
            transcript = transcript,
            resolvedSource = ResolvedPlaybackSource.Unavailable(
                PlaybackSourceEntry("revoked-2"),
                UnavailableReason.PERMISSION_REVOKED,
            ),
        )
        assertFalse(engine.isPlaying)
        assertTrue(controller.state.value.textAvailable)
        assertFalse(controller.state.value.sourceAvailable)
    }

    @Test
    fun playbackBarShowsRelinkWhenRevokedAndBySegmentsBadgeWhenUntimed() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        val untimed = Transcript(
            segments = listOf(TranscriptSegment(0.3, 2.55, "Да, да, в пять")),
            durationSeconds = 2.55,
        )
        controller.attach(
            recordId = "old-1",
            transcript = untimed,
            resolvedSource = ResolvedPlaybackSource.Unavailable(
                PlaybackSourceEntry("old-1"),
                UnavailableReason.PERMISSION_REVOKED,
            ),
        )

        val snapshot = controller.state.value
        var relinkClicked = false
        compose.setContent {
            GigaAmTheme {
                GigaAmApp(
                    state = TranscriptionState.Done("old.wav", untimed, "v3", 1),
                    records = emptyList(),
                    opened = null,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    playbackState = snapshot,
                    onRelinkSource = { relinkClicked = true },
                )
            }
        }

        // Текст стенограммы доступен даже при отозванном доступе к файлу.
        compose.onNodeWithText("Да, да, в пять").assertIsDisplayed()
        compose.onNodeWithTag(PLAYBACK_BAR_TAG).assertIsDisplayed()
        compose.onNodeWithTag(PLAYBACK_RELINK_TAG).assertIsDisplayed().performClick()
        assertTrue(relinkClicked)
    }

    @Test
    fun playbackBarShowsBySegmentsAndReturnToPlaybackButtonsWhenFollowingPaused() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        val untimed = Transcript(
            segments = listOf(TranscriptSegment(0.3, 2.55, "Да, да, в пять")),
            durationSeconds = 2.55,
        )
        val entry = PlaybackSourceEntry("rec-1", contentUri = "content://docs/a.wav", audioTrackIndex = 1, durationMs = 2550L)
        controller.attach("rec-1", untimed, ResolvedPlaybackSource.ContentDocument(entry, Uri.parse(entry.contentUri)))
        controller.onManualScroll()

        val snapshot = controller.state.value
        var returned = false
        compose.setContent {
            GigaAmTheme {
                GigaAmApp(
                    state = TranscriptionState.Done("a.wav", untimed, "v3", 1),
                    records = emptyList(),
                    opened = null,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    playbackState = snapshot,
                    onReturnToPlayback = { returned = true },
                )
            }
        }

        compose.onNodeWithTag(PLAYBACK_MODE_BADGE_TAG).assertIsDisplayed()
        compose.onNodeWithTag(PLAYBACK_RETURN_TAG).assertIsDisplayed().performClick()
        assertTrue(returned)
    }
}
