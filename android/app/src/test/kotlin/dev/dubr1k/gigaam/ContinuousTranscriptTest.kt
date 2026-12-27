package dev.dubr1k.gigaam

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Selection
import android.text.Spannable
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.descendants
import dev.dubr1k.gigaam.audio.PlaybackUiState
import dev.dubr1k.gigaam.audio.TranscriptRange
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.diarization.SpeakerAssignment
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.ContinuousDocument
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.RESULT_MENU_BUTTON_TAG
import dev.dubr1k.gigaam.ui.TranscriptTextView
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-rRU-w360dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContinuousTranscriptTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val source = Transcript(listOf(
        TranscriptSegment(0.0, 1.0, "План на пятницу.", "Анна"),
        TranscriptSegment(1.0, 2.0, "  Да, да. ", "Борис", words = listOf(TimedWord(1500L, 1800L, 6, 8))),
        TranscriptSegment(2.0, 3.0, "Подготовлю отчёт.", "Борис"),
        TranscriptSegment(3.0, 4.0, "Согласуем план.", "Анна"),
    ), 4.0)
    private val playback = mutableStateOf(PlaybackUiState(sourceAvailable = true, durationMs = 4000L))
    private var seek: Long? = null
    private val root get() = compose.activity.window.decorView as android.view.ViewGroup
    private val reader get() = root.descendants.filterIsInstance<TranscriptTextView>().single()
    private val clipboard get() = compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    private fun open(transcript: Transcript = source) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = TranscriptionState.Done("Встреча.wav", transcript, "GigaAM"),
                    records = emptyList(), opened = null, onPickFile = {}, onOpenRecord = {},
                    onDeleteRecord = {}, onExport = {}, onCloseRecord = {}, onReset = {},
                    playbackState = playback.value,
                    onManualScroll = { playback.value = playback.value.copy(isFollowing = false) },
                    onBlockTap = { block, offset -> seek = block.targetAtUtf16(offset)?.startMs },
                )
            }
        }
        compose.onNodeWithTag(RESULT_MENU_BUTTON_TAG).performClick()
    }

    private fun capture(name: String) = compose.runOnIdle {
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(image))
        File("build/$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun selectAcrossBlocksAndSeekToSecondWordWithoutChangingSource() {
        open()
        compose.onNodeWithText("Без тайм-кодов").performClick()
        compose.onNodeWithTag("transcript-block-0").assertDoesNotExist()
        compose.runOnIdle {
            val view = reader
            assertEquals(source.text, view.text.toString())
            assertTrue(view.isTextSelectable)
            val offset = source.text.indexOf("да.")
            val x = view.totalPaddingLeft + view.layout.getPrimaryHorizontal(offset) + 1f
            val y = view.totalPaddingTop + view.layout.getLineBaseline(view.layout.getLineForOffset(offset)).toFloat()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(100L, 100L + action, action, x, y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            assertEquals(1500L, seek)
            Selection.setSelection(view.text as Spannable, 5, offset + 2)
            playback.value = playback.value.copy(activePosition = ActivePosition(2, null))
        }
        compose.runOnIdle {
            assertTrue(reader.onTextContextMenuItem(android.R.id.copy))
            assertEquals("на пятницу. Да, да", clipboard)
        }
        compose.onNodeWithTag("find-open").performClick()
        compose.onNodeWithTag("find-query").performTextReplacement("пятницу. да")
        compose.waitUntil(5000) { compose.onAllNodes(hasText("1 / 1")).fetchSemanticsNodes().isNotEmpty() }
        capture("continuous-transcript")
        compose.onNodeWithTag("find-close").performClick()
        compose.onNodeWithTag(RESULT_MENU_BUTTON_TAG).performClick()
        compose.onNodeWithText("По фрагментам").performClick()
        compose.onNodeWithText("0:00 — 0:01").assertIsDisplayed()
        compose.onNodeWithText("Борис").assertIsDisplayed()
    }

    @Test fun longRecordingFollowsPlaybackAndSearchWithoutLosingSelection() {
        val transcript = Transcript(List(2000) { i ->
            TranscriptSegment(i.toDouble(), i + 1.0, if (i == 0 || i == 1999) "Цель встречи" else "Обсуждение вопроса $i.")
        }, 2000.0)
        open(transcript)
        compose.onNodeWithText("Без тайм-кодов").performClick()
        compose.runOnIdle { playback.value = playback.value.copy(activePosition = ActivePosition(1999, null)) }
        compose.runOnIdle {
            assertTrue(reader.scrollY > reader.height)
            val end = reader.text.length
            Selection.setSelection(reader.text as Spannable, end - 7500, end)
            playback.value = playback.value.copy(activePosition = ActivePosition(0, null))
        }
        compose.runOnIdle {
            assertTrue(reader.scrollY > reader.height)
            reader.onTextContextMenuItem(android.R.id.copy)
            assertEquals(transcript.text.takeLast(7500), clipboard)
        }
        compose.onNodeWithTag("find-open").performClick()
        compose.onNodeWithTag("find-query").performTextReplacement("цель")
        compose.waitUntil(5000) { compose.onAllNodes(hasText("1 / 2")).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(0, reader.scrollY) }
        compose.onNodeWithTag("find-next").performClick()
        compose.runOnIdle { assertTrue(reader.scrollY > reader.height) }
    }

    @Test fun swipingTheDocumentStopsFollowingWithoutSeeking() {
        open(Transcript(List(400) { i -> TranscriptSegment(i.toDouble(), i + 1.0, "Реплика номер $i.") }, 400.0))
        compose.onNodeWithText("Без тайм-кодов").performClick()
        compose.runOnIdle {
            val view = reader
            val start = android.os.SystemClock.uptimeMillis()
            for (step in 0..6) {
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    6 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val event = MotionEvent.obtain(start, start + step * 30L, action,
                    view.width / 2f, view.height * (0.8f - step * 0.1f), 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            assertTrue(view.scrollY > 0)
            assertFalse(playback.value.isFollowing)
            assertNull(seek)
        }
    }

    @Test fun pickerKeepsHiddenChoicesAndCopiesInRecordingOrder() {
        open()
        compose.onNodeWithText("Выбрать реплики").performClick()
        compose.onNodeWithTag("reply-1").performClick()
        compose.onNodeWithTag("reply-find").performClick()
        val input = compose.onNodeWithTag("reply-query")
        input.performTextReplacement(" ПЛАН ")
        compose.onNodeWithTag("reply-1").assertDoesNotExist()
        compose.onNodeWithText("Выбрать найденные").performClick()
        compose.onNodeWithText("Выбрано: 3").assertIsDisplayed()
        capture("reply-picker")
        compose.onNodeWithText("Снять с найденных").performClick()
        input.performTextReplacement("несуществующий")
        compose.onNodeWithText("Реплик не найдено").assertIsDisplayed()
        input.performTextReplacement("анна")
        compose.onNodeWithTag("reply-0").performClick()
        compose.onNodeWithTag("reply-find").performClick()
        compose.onNodeWithTag("reply-1").assertIsOn()
        compose.onNodeWithTag("reply-copy").performClick()
        compose.runOnIdle { assertEquals("Анна: План на пятницу.\nБорис: Да, да. Подготовлю отчёт.", clipboard) }
    }

    @Test fun selectedIntervalCrossesMergedRepliesAndFallsBackToUntimedSegments() {
        val document = ContinuousDocument(SpeakerAssignment.readingBlocks(source.segments))
        val secondDa = document.text.indexOf("да.")
        assertEquals(TranscriptRange(1500L, 1800L), document.selectedRange(secondDa, secondDa + 3))
        assertEquals(TranscriptRange(1500L, 4000L), document.selectedRange(document.text.length, secondDa))
        // Первое «Да» в выбранной реплике не размечено, поэтому включаем и её конец.
        assertEquals(TranscriptRange(0L, 2000L), document.selectedRange(1, secondDa + 1))
        assertEquals(TranscriptRange(1000L, 2000L), document.selectedRange(secondDa - 4, secondDa - 2))
        assertNull(document.selectedRange(secondDa, secondDa))
    }

    @Test fun offsetsSurviveSurrogatePairsBlankSegmentsAndMergedSpeakerTurns() {
        val document = ContinuousDocument(SpeakerAssignment.readingBlocks(listOf(
            TranscriptSegment(0.0, 1.0, "𝄞"), TranscriptSegment(1.0, 2.0, " "),
        ) + source.segments))
        assertEquals("да", document.text.substring(document.highlight(ActivePosition(3, 0))!!))
        assertEquals("Подготовлю отчёт.", document.text.substring(document.highlight(ActivePosition(4, null))!!))
        assertNull(document.highlight(ActivePosition(1, null)))
        assertEquals(2, document.blockAt(document.text.indexOf("Да")))
    }
}
