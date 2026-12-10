package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.LIVE_TEXT_TAG
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Экран проверяется во всех состояниях на JVM: без телефона и без моделей. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class GigaAmAppTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setState(
        state: TranscriptionState,
        records: List<dev.dubr1k.gigaam.core.history.HistoryRecord> = emptyList(),
        opened: dev.dubr1k.gigaam.core.history.HistoryRecord? = null,
    ) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = state,
                    records = records,
                    opened = opened,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                )
            }
        }
    }

    @Test
    fun emptyStateShowsTitleAndPickButton() {
        setState(TranscriptionState.Empty)

        compose.onNodeWithText(context.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.empty_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_pick_file)).assertIsDisplayed()
    }

    @Test
    fun transcribingStateShowsFileNameAndProgress() {
        setState(TranscriptionState.Transcribing("интервью.m4a", durationSeconds = 60.0, processedSeconds = 30.0))

        compose.onNodeWithText("интервью.m4a").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.state_transcribing)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.progress_percent, 50)).assertIsDisplayed()
    }

    @Test
    fun doneStateShowsSegmentsWithTimecodes() {
        val transcript = Transcript(
            segments = listOf(
                TranscriptSegment(0.0, 4.5, "Добрый день."),
                TranscriptSegment(4.5, 9.0, "Начнём встречу."),
            ),
            durationSeconds = 9.0,
        )
        setState(TranscriptionState.Done("встреча.mp4", transcript))

        compose.onNodeWithText("встреча.mp4").assertIsDisplayed()
        compose.onNodeWithText("Добрый день.").assertIsDisplayed()
        compose.onNodeWithText("Начнём встречу.").assertIsDisplayed()
        compose.onNodeWithText("0:00 — 0:04").assertIsDisplayed()
    }

    @Test
    fun failedStateShowsMessage() {
        setState(TranscriptionState.Failed("битый.mkv", "В файле нет звуковой дорожки"))

        compose.onNodeWithText(context.getString(R.string.state_failed)).assertIsDisplayed()
        compose.onNodeWithText("В файле нет звуковой дорожки").assertIsDisplayed()
    }

    @Test
    fun queueShowsPositionAndLiveText() {
        setState(
            TranscriptionState.Transcribing(
                fileName = "встреча-2.m4a",
                durationSeconds = 60.0,
                processedSeconds = 15.0,
                index = 2,
                total = 3,
                partial = "Первая фраза уже распознана.",
            ),
        )

        // Локаль теста может быть английской: берём строку из ресурсов, а не пишем литерал.
        compose.onNodeWithText(context.getString(R.string.queue_position, 2, 3)).assertIsDisplayed()
        compose.onNodeWithText("встреча-2.m4a").assertIsDisplayed()
        compose.onNodeWithTag(LIVE_TEXT_TAG).assertIsDisplayed()
        compose.onNodeWithText("Первая фраза уже распознана.").assertIsDisplayed()
    }

    @Test
    fun queueWithoutStreamingShowsHintInsteadOfText() {
        setState(
            TranscriptionState.Transcribing(
                fileName = "встреча.m4a",
                durationSeconds = 60.0,
                processedSeconds = 5.0,
                partial = "",
            ),
        )

        compose.onNodeWithText(context.getString(R.string.queue_partial_hint)).assertIsDisplayed()
        compose.onNodeWithTag(LIVE_TEXT_TAG).assertDoesNotExist()
    }

    @Test
    fun completedQueueListsFailedFiles() {
        setState(
            TranscriptionState.Done(
                fileName = "третий.wav",
                transcript = Transcript(
                    segments = listOf(TranscriptSegment(0.0, 1.0, "Реплика")),
                    durationSeconds = 1.0,
                ),
                completed = 2,
                failed = listOf("битый.wav"),
            ),
        )

        compose.onNodeWithText(context.getString(R.string.queue_done, 2, 3)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.queue_failed, "битый.wav")).assertIsDisplayed()
    }

    @Test
    fun topBarOpensModelsScreen() {
        var opened = 0
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = TranscriptionState.Empty,
                    records = emptyList(),
                    opened = null,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    onOpenModels = { opened += 1 },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.action_models)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_models)).performClick()

        assertEquals("кнопка должна открывать экран моделей", 1, opened)
    }
}
