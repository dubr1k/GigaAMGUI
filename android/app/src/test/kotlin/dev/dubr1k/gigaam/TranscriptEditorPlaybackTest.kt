package dev.dubr1k.gigaam

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.audio.PlaybackEngine
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.PlaybackUiState
import dev.dubr1k.gigaam.audio.ResolvedPlaybackSource
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.UnavailableReason
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.WordEditMapper
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel.Edit
import dev.dubr1k.gigaam.ui.EDIT_PLAY_PAUSE_TAG
import dev.dubr1k.gigaam.ui.TranscriptEditor
import dev.dubr1k.gigaam.ui.TranscriptEditorRoute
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class TranscriptEditorPlaybackTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private class FakePlaybackEngine : PlaybackEngine {
        var currentListener: PlaybackEngine.Listener? = null
        var openedUri: Uri? = null
        var lastSeekMs: Long? = null
        var isPlaying: Boolean = false
        val calls = mutableListOf<String>()

        override fun setListener(listener: PlaybackEngine.Listener?) {
            currentListener = listener
        }

        override fun open(uri: Uri, audioTrackIndex: Int, recordId: String) {
            openedUri = uri
            calls += "open($recordId)"
        }

        override fun seekTo(positionMs: Long) {
            lastSeekMs = positionMs
            calls += "seek($positionMs)"
        }

        var output: android.view.TextureView? = null
        override fun setVideoOutput(view: android.view.TextureView?) {
            output = view
        }

        override fun play(endMs: Long?) {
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

        override fun setSpeed(speed: Float) = Unit

        override fun release() = Unit
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val record = HistoryRecord(
        id = "rec-1",
        fileName = "meeting.wav",
        createdAtMillis = 0L,
        durationSeconds = 4.0,
        segments = listOf(
            TranscriptSegment(
                startSeconds = 0.3,
                endSeconds = 3.0,
                text = "Да, да, в пять",
                words = listOf(
                    TimedWord(300L, 500L, 0, 2),
                    TimedWord(900L, 1100L, 4, 6),
                    TimedWord(2100L, 2200L, 8, 9),
                    TimedWord(2300L, 2800L, 10, 14),
                ),
            ),
        ),
    )

    private fun updateDraft(draft: Edit, index: Int, text: String?, speaker: String?): Edit {
        val source = draft.original.segments[index]
        val current = draft.row(index)
        val row = when {
            text == null && speaker == null -> source
            text != null -> current.copy(
                text = text,
                words = WordEditMapper.preserveTimingsOnEdit(source.text, text.trim(), source.words),
            )
            else -> current.copy(speaker = speaker)
        }
        val changes = if (row == source) draft.changes - index else draft.changes + (index to row)
        return draft.copy(changes = changes)
    }

    private fun resolve(recordId: String) = ResolvedPlaybackSource.LocalFile(
        PlaybackSourceEntry(recordId = recordId, durationMs = 4000L),
        File("/tmp/$recordId.wav"),
    )

    @Test
    fun playFromCursorUsesMappedWordAndPauseKeepsTypingAndFocus() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        var draft by mutableStateOf(Edit(record))
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                TranscriptEditorRoute(
                    draft = draft,
                    change = { index, text, speaker -> draft = updateDraft(draft, index, text, speaker) },
                    save = {},
                    discard = {},
                    controller = controller,
                    resolveSource = ::resolve,
                )
            }
        }
        compose.waitUntil(5000) {
            val state = controller.state.value
            state.recordId == record.id && state.sourceAvailable
        }

        // Обычный клик по полю ставит курсор, но не запускает воспроизведение.
        val field = compose.onNodeWithTag("edit-text-0")
        field.performClick()
        compose.waitForIdle()
        assertTrue(engine.calls.none { it == "play" || it.startsWith("seek") })

        // После правки однозначные слова сохраняют метки через WordEditMapper.
        field.performTextReplacement("Да, да, в шесть")
        field.performTextInputSelection(TextRange(5, 5))
        compose.waitForIdle()
        compose.onNodeWithTag(EDIT_PLAY_PAUSE_TAG).performClick()
        compose.waitForIdle()

        assertEquals(900L, engine.lastSeekMs)
        assertTrue(engine.isPlaying)
        assertTrue(controller.state.value.isPlaying)
        compose.onNodeWithContentDescription(context.getString(R.string.playback_pause)).assertExists()

        // Воспроизведение не сбрасывает фокус и не теряет набранный текст.
        field.assertIsFocused()
        field.performTextInput("!")
        compose.waitForIdle()
        assertTrue(draft.row(0).text.contains("!"))

        compose.onNodeWithTag(EDIT_PLAY_PAUSE_TAG).performClick()
        compose.waitForIdle()
        assertFalse(engine.isPlaying)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(engine.calls.contains("pause"))
        compose.onNodeWithContentDescription(context.getString(R.string.edit_play_from_cursor)).assertExists()
    }

    @Test
    fun changingVideoModePreservesFocusEditsAndTheSelectedWord() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        var draft by mutableStateOf(Edit(record))
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                TranscriptEditorRoute(
                    draft = draft,
                    change = { index, text, speaker -> draft = updateDraft(draft, index, text, speaker) },
                    save = {}, discard = {}, controller = controller, resolveSource = ::resolve,
                )
            }
        }
        compose.waitUntil(5000) { controller.state.value.sourceAvailable }
        compose.runOnIdle { engine.currentListener!!.onVideoTrack(16f / 9f, false) }
        val field = compose.onNodeWithTag("edit-text-0")
        field.performScrollTo().performClick()
        field.performTextReplacement("Да, да, в шесть")
        field.performTextInputSelection(TextRange(4, 6))
        compose.onNodeWithTag("video-audio-only").performClick()
        field.assertIsFocused()
        compose.onNodeWithTag("video-frame").assertDoesNotExist()
        compose.onNodeWithTag("save-video-clip").assertIsDisplayed()
        compose.onNodeWithTag("video-mode").performClick()
        compose.onNodeWithTag("play-selection").performClick()
        compose.waitForIdle()
        assertEquals(900L, engine.lastSeekMs)
        field.assertIsFocused().performTextInput("нет")
        compose.waitForIdle()
        assertEquals("Да, нет, в шесть", draft.row(0).text)
        assertEquals(1, engine.calls.count { it.startsWith("open(") })
    }

    @Test
    fun leavingEditorStopsAndDetachesOwnedSource() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        var open by mutableStateOf(true)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                if (open) {
                    TranscriptEditorRoute(
                        draft = Edit(record),
                        change = { _, _, _ -> },
                        save = {},
                        discard = {},
                        controller = controller,
                        resolveSource = ::resolve,
                    )
                } else {
                    androidx.compose.material3.Text("left")
                }
            }
        }
        compose.waitUntil(5000) { controller.state.value.recordId == record.id }
        compose.onNodeWithTag(EDIT_PLAY_PAUSE_TAG).performClick()
        compose.waitForIdle()
        assertTrue(engine.isPlaying)

        compose.runOnIdle { open = false }
        compose.waitForIdle()
        assertFalse(engine.isPlaying)
        assertNull(engine.openedUri)
        assertNull(controller.state.value.recordId)
    }

    @Test
    fun lifecycleStopPausesOwnedPlaybackWithoutDetaching() {
        val engine = FakePlaybackEngine()
        val controller = TranscriptPlayerController(engine)
        val owner = TestLifecycleOwner().apply { registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                GigaAmTheme(dynamicColor = false) {
                    TranscriptEditorRoute(
                        draft = Edit(record),
                        change = { _, _, _ -> },
                        save = {},
                        discard = {},
                        controller = controller,
                        resolveSource = ::resolve,
                    )
                }
            }
        }
        compose.waitUntil(5000) { controller.state.value.recordId == record.id }
        compose.onNodeWithTag(EDIT_PLAY_PAUSE_TAG).performClick()
        compose.waitForIdle()
        assertTrue(engine.isPlaying)

        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        assertFalse(engine.isPlaying)
        assertEquals(record.id, controller.state.value.recordId)
    }

    @Test
    fun unavailableSourceDisablesPlayAndExplainsWhy() {
        var played = false
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                TranscriptEditor(
                    draft = Edit(record),
                    change = { _, _, _ -> },
                    save = {},
                    discard = {},
                    playbackState = PlaybackUiState(
                        recordId = record.id,
                        sourceAvailable = false,
                        unavailableReason = UnavailableReason.PERMISSION_REVOKED,
                    ),
                    onPlayFromCursor = { played = true },
                    onPause = {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.playback_source_revoked)).assertIsDisplayed()
        compose.onNodeWithTag(EDIT_PLAY_PAUSE_TAG).assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertFalse(played)
    }
}
