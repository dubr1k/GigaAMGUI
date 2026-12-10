package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Журнал и меню выгрузки: проверяем, что записи видны и форматы предлагаются. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class JournalScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val record = HistoryRecord(
        id = "rec-1",
        fileName = "встреча-2026.mp4",
        createdAtMillis = 1_766_000_000_000,
        durationSeconds = 125.0,
        segments = listOf(
            TranscriptSegment(0.0, 4.0, "Добрый день."),
            TranscriptSegment(4.0, 9.0, "Начнём встречу."),
        ),
    )

    private fun setContent(
        state: TranscriptionState,
        records: List<HistoryRecord> = emptyList(),
        opened: HistoryRecord? = null,
        onExport: (dev.dubr1k.gigaam.core.export.ExportFormat) -> Unit = {},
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
                    onExport = onExport,
                    onCloseRecord = {},
                    onReset = {},
                )
            }
        }
    }

    @Test
    fun journalShowsRecordCard() {
        setContent(TranscriptionState.Empty, records = listOf(record))

        compose.onNodeWithText(context.getString(R.string.journal_title)).assertIsDisplayed()
        compose.onNodeWithText("встреча-2026.mp4").assertIsDisplayed()
        compose.onNodeWithText("Добрый день. Начнём встречу.").assertIsDisplayed()
    }

    @Test
    fun openedRecordShowsSegmentsAndExportButton() {
        setContent(TranscriptionState.Empty, records = listOf(record), opened = record)

        compose.onNodeWithText("встреча-2026.mp4").assertIsDisplayed()
        compose.onNodeWithText("Добрый день.").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_export)).assertIsDisplayed()
    }

    @Test
    fun exportSheetListsAllFormats() {
        setContent(TranscriptionState.Empty, records = listOf(record), opened = record)

        compose.onNodeWithText(context.getString(R.string.action_export)).performClick()

        compose.onNodeWithText(context.getString(R.string.export_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_txt)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_srt)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_vtt)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_markdown)).assertIsDisplayed()
    }

    @Test
    fun emptyJournalInvitesToPickFile() {
        setContent(TranscriptionState.Empty)

        compose.onNodeWithText(context.getString(R.string.empty_title)).assertIsDisplayed()
        // Кнопка одна — плавающая в правом нижнем углу.
        compose.onNodeWithText(context.getString(R.string.action_pick_files)).assertIsDisplayed()
    }
}
