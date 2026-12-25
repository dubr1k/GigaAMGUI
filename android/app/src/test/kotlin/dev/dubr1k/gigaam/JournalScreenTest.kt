package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.JournalAction
import dev.dubr1k.gigaam.ui.JournalSelection
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Журнал и меню выгрузки: проверяем, что записи видны и форматы предлагаются. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class JournalScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val audio = java.io.File("диктофон.wav")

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
        onExport: (ExportFormat) -> Unit = {},
        recordings: List<dev.dubr1k.gigaam.recording.SavedRecording> = emptyList(),
        onTranscribeAudio: (java.io.File) -> Unit = {},
        onShareAudio: (java.io.File) -> Unit = {},
        onOpenRecord: (String) -> Unit = {},
        onDeleteRecord: (String) -> Unit = {},
        onJournalAction: (JournalAction, JournalSelection) -> Unit = { _, _ -> },
        onBack: () -> Unit = {},
    ) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = state,
                    records = records,
                    opened = opened,
                    recordings = recordings,
                    onTranscribeRecording = onTranscribeAudio,
                    onShareRecording = onShareAudio,
                    onPickFile = {},
                    onOpenRecord = onOpenRecord,
                    onDeleteRecord = onDeleteRecord,
                    onExport = onExport,
                    onCloseRecord = {},
                    onReset = {},
                    onJournalAction = onJournalAction,
                    onBack = onBack,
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
    fun recordingsTabOffersAudioActionsSeparatelyFromTranscriptHistory() {
        var transcribed: java.io.File? = null
        var shared: java.io.File? = null
        setContent(
            TranscriptionState.Empty,
            records = listOf(record),
            recordings = listOf(dev.dubr1k.gigaam.recording.SavedRecording(audio, 0)),
            onTranscribeAudio = { transcribed = it },
            onShareAudio = { shared = it },
        )
        compose.onNodeWithText(audio.name).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.recording_tab_audio)).performClick()
        compose.onNodeWithText(record.fileName).assertDoesNotExist()
        compose.onNodeWithText(audio.name).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.recording_transcribe)).performClick()
        compose.onNodeWithText(context.getString(R.string.recording_share_audio)).performClick()
        org.junit.Assert.assertEquals(audio, transcribed)
        org.junit.Assert.assertEquals(audio, shared)
    }

    @Test
    fun openedRecordShowsSegmentsAndExportButton() {
        setContent(TranscriptionState.Empty, records = listOf(record), opened = record)

        compose.onNodeWithText("встреча-2026.mp4").assertIsDisplayed()
        compose.onNodeWithText("Добрый день.").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.result_details_action)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_copy_short)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_export)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_share_transcript)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_delete)).assertIsDisplayed()
    }

    @Test
    fun openedRecordSwitchesViewsWithoutChangingTheResult() {
        setContent(TranscriptionState.Empty, records = listOf(record), opened = record)
        fun toggle() {
            compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
            compose.onNodeWithTag("transcript-toggle-view").performClick()
        }
        toggle()
        compose.onNodeWithTag("transcript-block-0").assertDoesNotExist()
        compose.onNodeWithText(record.fileName).assertIsDisplayed()
        toggle()
        compose.onNodeWithText("Добрый день.").assertIsDisplayed()
    }

    @Test
    fun openedRecordWithoutSpeakerLabelsOffersOnlyGeneralFormats() {
        setContent(TranscriptionState.Empty, records = listOf(record), opened = record)

        compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.action_export)).performClick()

        compose.onNodeWithText(context.getString(R.string.export_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_txt)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_srt)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_vtt)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_markdown)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_txt_diarize)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.format_txt_diarize_timecodes)).assertDoesNotExist()
    }

    @Test
    fun reopenedDiarizedRecordCanExportSpeakersEvenWhenLastResultHadNone() {
        val labelled = record.copy(segments = record.segments.map { it.copy(speaker = "A") })
        var selected: ExportFormat? = null
        setContent(TranscriptionState.Done("other", record.toTranscript(), "GigaAM v3 CTC"), opened = labelled, onExport = { selected = it })

        compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.action_export)).performClick()
        compose.onNodeWithText(context.getString(R.string.format_txt_diarize_timecodes)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.format_txt_diarize)).performClick()
        assertEquals(ExportFormat.TXT_DIARIZE, selected)
    }

    @Test
    fun emptyJournalInvitesToPickFile() {
        setContent(TranscriptionState.Empty)

        compose.onNodeWithText(context.getString(R.string.empty_title)).assertIsDisplayed()
        // Кнопка одна — плавающая в правом нижнем углу; её надпись скрыта от
        // семантики Material 3, поэтому ищем по имени доступности.
        compose.onNodeWithContentDescription(context.getString(R.string.action_pick_files)).assertIsDisplayed()
    }

    @Test
    fun transcriptSelectionLongPressAndBackPreserveNormalOpen() {
        val second = record.copy(id = "rec-2", fileName = "совещание.mp3")
        var opened: String? = null
        var backs = 0
        setContent(
            TranscriptionState.Empty,
            records = listOf(record, second),
            onOpenRecord = { opened = it },
            onBack = { backs++ },
        )

        compose.onNodeWithText(record.fileName).performTouchInput { longClick() }
        compose.onNodeWithTag("journal-select-${record.id}").assertIsOn()
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 1)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_pick_files)).assertDoesNotExist()
        compose.onNodeWithText(second.fileName).performTouchInput { longClick() }
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 2)).assertIsDisplayed()
        compose.onNodeWithText(second.fileName).performTouchInput { longClick() }
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 1)).assertIsDisplayed()
        compose.onNodeWithTag("journal-select-${second.id}").performClick()
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 2)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.journal_clear_selection)).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 2)).assertDoesNotExist()
        compose.onNodeWithText(record.fileName).performClick()
        assertEquals(record.id, opened)
        assertEquals(0, backs)
    }

    @Test
    fun transcriptsSelectAllShareZipAndConfirmDelete() {
        val second = record.copy(id = "rec-2", fileName = "другая.mp3")
        val actions = mutableListOf<Pair<JournalAction, JournalSelection>>()
        setContent(
            TranscriptionState.Empty,
            records = listOf(record, second),
            onJournalAction = { action, selection -> actions += action to selection },
        )
        val more = context.getString(R.string.journal_more_actions)
        compose.onNodeWithTag("journal-select-${record.id}").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.journal_select_all)).performClick()
        compose.onNodeWithTag("journal-select-${second.id}").assertIsOn()
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.recording_transcribe)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.journal_share)).performClick()
        assertEquals(JournalAction.SHARE to JournalSelection.Text(listOf(record, second)), actions.single())

        compose.onNodeWithTag("journal-select-${second.id}").performClick()
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_share_zip)).performClick()
        assertEquals(JournalAction.SHARE_ZIP to JournalSelection.Text(listOf(second)), actions.last())

        compose.onNodeWithTag("journal-select-${record.id}").performClick()
        compose.onNodeWithTag("journal-select-${second.id}").performClick()
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.action_delete)).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_delete_text_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.journal_delete_text_message, 2, "${record.fileName}\n${second.fileName}")).assertIsDisplayed()
        assertEquals(2, actions.size)
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        assertEquals(2, actions.size)
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.action_delete)).performClick()
        compose.onNodeWithTag("journal-confirm-delete").performClick()
        assertEquals(JournalAction.DELETE to JournalSelection.Text(listOf(record, second)), actions.last())
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 2)).assertDoesNotExist()
    }

    @Test
    fun audioSelectionSupportsTranscriptionShareAndZipWithoutCrossingTabs() {
        val first = dev.dubr1k.gigaam.recording.SavedRecording(audio, 0)
        val second = dev.dubr1k.gigaam.recording.SavedRecording(java.io.File("вторая.wav"), 1)
        val actions = mutableListOf<Pair<JournalAction, JournalSelection>>()
        setContent(
            TranscriptionState.Empty,
            records = listOf(record),
            recordings = listOf(first, second),
            onJournalAction = { action, selection -> actions += action to selection },
        )
        compose.onNodeWithTag("journal-select-${record.id}").performClick()
        compose.onNodeWithText(context.getString(R.string.recording_tab_audio)).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 1)).assertDoesNotExist()

        compose.onNodeWithText(audio.name).performTouchInput { longClick() }
        compose.onNodeWithTag("journal-select-${audio.absolutePath}").assertIsOn()
        val more = context.getString(R.string.journal_more_actions)
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.recording_transcribe)).performClick()
        assertEquals(JournalAction.TRANSCRIBE to JournalSelection.Audio(listOf(first)), actions.last())

        compose.onNodeWithTag("journal-select-${audio.absolutePath}").performClick()
        compose.onNodeWithTag("journal-select-${second.file.absolutePath}").performClick()
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_share)).performClick()
        assertEquals(JournalAction.SHARE to JournalSelection.Audio(listOf(first, second)), actions.last())

        compose.onNodeWithTag("journal-select-${audio.absolutePath}").performClick()
        compose.onNodeWithTag("journal-select-${second.file.absolutePath}").performClick()
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_save_zip)).performClick()
        assertEquals(JournalAction.SAVE_ZIP to JournalSelection.Audio(listOf(first, second)), actions.last())
        compose.onNodeWithTag("journal-select-${audio.absolutePath}").performClick()
        compose.onNodeWithTag("journal-select-${second.file.absolutePath}").performClick()
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_share_zip)).performClick()
        assertEquals(JournalAction.SHARE_ZIP to JournalSelection.Audio(listOf(first, second)), actions.last())

        compose.onNodeWithText(context.getString(R.string.recording_tab_transcripts)).performClick()
        compose.onNodeWithTag("journal-select-${record.id}").assertIsOff()
    }

    @Test
    fun audioDeleteRequiresConfirmation() {
        val first = dev.dubr1k.gigaam.recording.SavedRecording(audio, 0)
        val actions = mutableListOf<Pair<JournalAction, JournalSelection>>()
        setContent(
            TranscriptionState.Empty,
            records = listOf(record),
            recordings = listOf(first),
            onJournalAction = { action, selection -> actions += action to selection },
        )
        compose.onNodeWithText(context.getString(R.string.recording_tab_audio)).performClick()
        compose.onNodeWithTag("journal-select-${audio.absolutePath}").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.journal_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.action_delete)).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_delete_audio_message, 1, audio.name)).assertIsDisplayed()
        assertEquals(emptyList<Pair<JournalAction, JournalSelection>>(), actions)
        compose.onNodeWithTag("journal-confirm-delete").performClick()
        assertEquals(JournalAction.DELETE to JournalSelection.Audio(listOf(first)), actions.single())
    }

    @Test
    fun detailDeleteIsConfirmedBeforeCallingStore() {
        var deleted: String? = null
        setContent(TranscriptionState.Empty, records = listOf(record), opened = record, onDeleteRecord = { deleted = it })
        val more = context.getString(R.string.result_more_actions)
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.action_delete)).performClick()
        assertEquals(null, deleted)
        compose.onNodeWithText(context.getString(R.string.journal_delete_text_message, 1, record.fileName)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        assertEquals(null, deleted)
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(context.getString(R.string.action_delete)).performClick()
        compose.onNodeWithTag("journal-confirm-delete").performClick()
        assertEquals(record.id, deleted)
    }

    @Test
    fun singleRowDeleteRequiresConfirmation() {
        val actions = mutableListOf<Pair<JournalAction, JournalSelection>>()
        setContent(
            TranscriptionState.Empty,
            records = listOf(record),
            onJournalAction = { action, selection -> actions += action to selection },
        )
        compose.onNodeWithTag("journal-select-${record.id}").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.journal_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.action_delete)).performClick()
        assertEquals(emptyList<Pair<JournalAction, JournalSelection>>(), actions)
        compose.onNodeWithText(context.getString(R.string.journal_delete_text_message, 1, record.fileName)).assertIsDisplayed()
        compose.onNodeWithTag("journal-confirm-delete").performClick()
        assertEquals(JournalAction.DELETE to JournalSelection.Text(listOf(record)), actions.single())
    }

    @Test
    fun selectionPrunesRemovedEntryAndNeverDispatchesIt() {
        val second = record.copy(id = "rec-2", fileName = "другая.mp3")
        val visible = mutableStateOf(listOf(record, second))
        val actions = mutableListOf<JournalSelection>()
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = TranscriptionState.Empty,
                    records = visible.value,
                    opened = null,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    onJournalAction = { _, selection -> actions += selection },
                )
            }
        }
        compose.onNodeWithTag("journal-select-${record.id}").performClick()
        compose.onNodeWithTag("journal-select-${second.id}").performClick()
        compose.runOnIdle { visible.value = listOf(second) }
        compose.onNodeWithText(context.getString(R.string.journal_selected_count, 1)).assertIsDisplayed()
        compose.onNodeWithTag("journal-select-${second.id}").assertIsOn()
        compose.onNodeWithContentDescription(context.getString(R.string.journal_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.journal_share)).performClick()
        assertEquals(listOf(JournalSelection.Text(listOf(second))), actions)
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rUS-w320dp-h640dp")
    fun contextualBarFitsNarrowScreenAndDeselectAllRestoresActions() {
        setContent(TranscriptionState.Empty, records = listOf(record))
        compose.onNodeWithTag("journal-select-${record.id}").performClick()
        val count = compose.onNodeWithText(context.getString(R.string.journal_selected_count, 1))
        count.assertIsDisplayed()
        val select = compose.onNodeWithContentDescription(context.getString(R.string.journal_deselect_all))
        select.assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.journal_more_actions)).assertIsDisplayed()
        val countBounds = count.getUnclippedBoundsInRoot()
        val selectBounds = select.getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(countBounds.right <= selectBounds.left)
        select.performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.action_pick_files)).assertIsDisplayed()
    }
}
