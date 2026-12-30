package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertIsNotEnabled
import dev.dubr1k.gigaam.transcription.TranscriptionViewModel
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import dev.dubr1k.gigaam.ai.AiModel
import dev.dubr1k.gigaam.ai.AiStore
import dev.dubr1k.gigaam.ai.Draft
import dev.dubr1k.gigaam.ai.ROUTER
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.diarization.SpeakerProgress
import dev.dubr1k.gigaam.core.diarization.SpeakerStage
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.ui.LIVE_TEXT_TAG
import dev.dubr1k.gigaam.ui.RECORD_LEVEL_TAG
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Экран проверяется во всех состояниях на JVM: без телефона и без моделей. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class GigaAmAppTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setState(
        state: TranscriptionState,
        records: List<dev.dubr1k.gigaam.core.history.HistoryRecord> = emptyList(),
        opened: dev.dubr1k.gigaam.core.history.HistoryRecord? = null,
        streaming: Boolean = true,
    ) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = state,
                    records = records,
                    opened = opened,
                    streaming = streaming,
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
    @Config(qualifiers = "ru-rRU-w411dp-h891dp")
    fun numberNoteAndProcessSavedText() {
        setState(TranscriptionState.Empty)
        compose.onNodeWithTag("notes-open").performClick()
        compose.onNodeWithTag("notes-new").performClick()
        val body = compose.onNodeWithTag("note-body")
        val menu = compose.onNodeWithContentDescription(context.getString(R.string.note_more))
        body.performTextReplacement("Один\n\nДва")
        val expected = "[1] Один\n\n[2] Два"
        repeat(2) {
            menu.performClick()
            compose.onNodeWithText("Нумерация абзацев").assertIsDisplayed().performClick()
            body.assert(hasText(expected))
        }
        menu.performClick()
        compose.onNodeWithText(context.getString(R.string.action_copy_short)).performClick()
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        assertEquals(expected, clipboard.primaryClip!!.getItemAt(0).text.toString())
        compose.onNodeWithTag("notes-back").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-body").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(expected).performClick()
        body.assert(hasText(expected))
        compose.onNodeWithText(context.getString(R.string.note_process)).performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-body").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(expected).assertIsDisplayed()
    }

    @Test fun createAndReopenLocalNote() {
        setState(TranscriptionState.Empty)
        compose.onNodeWithTag("notes-open").performClick()
        compose.onNodeWithTag("notes-new").performClick()
        compose.onNodeWithTag("note-body").performTextReplacement("Meeting draft")
        compose.onNodeWithTag("notes-back").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("note-body").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Meeting draft").performClick()
        compose.onNodeWithTag("note-body").assert(hasText("Meeting draft"))
    }

    @Test
    fun emptyStateShowsTitleAndPickButton() {
        setState(TranscriptionState.Empty)

        compose.onNodeWithText(context.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.empty_title)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.action_pick_files)).assertIsDisplayed()
    }

    @Test
    fun readingAudioStartsWithVisibleProgress() {
        setState(TranscriptionState.Decoding("meeting.wav", "GigaAM v4 CTC", fraction = 0.5f))
        compose.onNodeWithText(context.getString(R.string.progress_percent, 5)).assertIsDisplayed()
    }

    @Test
    fun transcribingStateShowsFileNameAndProgress() {
        setState(TranscriptionState.Transcribing("интервью.m4a", 60.0, 30.0, "GigaAM v3 (CTC)"))

        compose.onNodeWithText("интервью.m4a").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.state_transcribing)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.progress_percent, 54)).assertIsDisplayed()
    }

    @Test
    fun endOfAudioIsNotCompletionOfTheJob() {
        setState(TranscriptionState.Transcribing("a.m4a", 960.0, 960.0, "GigaAM v4"))
        compose.onNodeWithText(context.getString(R.string.progress_percent, 100)).assertDoesNotExist()
    }

    @Test
    fun speakerAnalysisReplacesRecognitionAndRetainsText() {
        setState(TranscriptionState.Transcribing(
            "a.m4a", 960.0, 960.0, "GigaAM v4", index = 2, total = 3, partial = "реплика",
            speakers = SpeakerProgress(SpeakerStage.EMBEDDINGS, 1, 4),
        ))
        compose.onNodeWithText(context.getString(R.string.state_transcribing)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.speaker_features)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.progress_percent, 83)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.queue_position, 2, 3)).assertIsDisplayed()
        compose.onNodeWithText("реплика").assertIsDisplayed()
    }

    @Test fun journalHasEditAction() {
        val record = dev.dubr1k.gigaam.core.history.HistoryRecord("one", "test.m4a", 1, 2.0,
            listOf(TranscriptSegment(0.0, 2.0, "Неверно", "А")))
        val path = java.nio.file.Files.createTempDirectory("edit-journal").toFile()
        val store = dev.dubr1k.gigaam.core.history.HistoryStore(path)
        store.save(record)
        val vm = TranscriptionViewModel(history = store, io = kotlinx.coroutines.Dispatchers.Main.immediate,
            decode = { _, _ -> error("decode") }, jobModel = { error("model") }, transcribe = { _, _, _ -> error("ASR") })
        vm.openRecord(record.id)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                val draft = vm.edit.collectAsState().value
                if (draft != null) dev.dubr1k.gigaam.ui.TranscriptEditor(draft, vm::changeRow, vm::saveEdit, vm::discardEdit)
                else GigaAmApp(TranscriptionState.Empty, vm.records.collectAsState().value, vm.opened.collectAsState().value,
                    {}, {}, {}, {}, {}, {}, onEdit = vm::beginEdit)
            }
        }
        compose.onNodeWithTag("edit-transcript").assertIsDisplayed().performClick()
        val field = compose.onNodeWithTag("edit-text-0")
        field.performTextReplacement(" ")
        compose.onNodeWithTag("edit-save").assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.edit_reset)).performClick()
        compose.onNodeWithText("Неверно").assertIsDisplayed()
        field.performTextReplacement("Верно.")
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        compose.onNodeWithText(context.getString(R.string.edit_continue)).performClick()
        compose.onNodeWithTag("edit-speaker-0").performTextReplacement("Ирина")
        compose.onNodeWithTag("edit-save").performClick()
        compose.onNodeWithText("Верно.").assertIsDisplayed()
        compose.onNodeWithText("Ирина").assertIsDisplayed()
        assertEquals(record.copy(segments = listOf(TranscriptSegment(0.0, 2.0, "Верно.", "Ирина"))), store.load("one"))
        path.deleteRecursively()
    }

    @Test fun consecutiveSpeakerUsesOneRow() {
        val transcript = Transcript(listOf(
            TranscriptSegment(0.0, 1.0, "Раз.", "Спикер 1"),
            TranscriptSegment(1.0, 2.0, "Два.", "Спикер 1"),
            TranscriptSegment(5.0, 6.0, "Три.", "Спикер 1"),
        ), 6.0)
        setState(TranscriptionState.Done("test.m4a", transcript, "GigaAM"))
        compose.onNodeWithText("Раз. Два. Три.").assertIsDisplayed()
        compose.onNodeWithText("Спикер 1").assertIsDisplayed()
        compose.onNodeWithText("0:00 — 0:06").assertIsDisplayed()
    }

    @Test fun offlineHistoryFromTranscriptCreatesSeparateNote() {
        val source = Transcript(listOf(TranscriptSegment(0.0, 1.0, "Original")), 1.0)
        val store = AiStore(context)
        val draft = Draft(ROUTER, AiModel("example"), "Summary", "Task", false)
        store.finish(store.begin(source.text, draft), "Edited")
        setState(TranscriptionState.Done("sample.wav", source, "GigaAM"))
        compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.note_process)).performClick()
        val result = context.getString(R.string.ai_result)
        compose.waitUntil(5000) { compose.onAllNodesWithText(result).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(result).performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Edited").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.ai_note)).performClick()
        compose.onNodeWithTag("note-body").assert(hasText("Edited"))
        assertEquals("Original", source.text)
    }

    @Test fun onlyChosenRepliesReachNote() {
        val transcript = Transcript(listOf(
            TranscriptSegment(0.0, 1.0, "First", "A"),
            TranscriptSegment(1.0, 2.0, "Second", "B"),
            TranscriptSegment(2.0, 3.0, "Third", "A"),
        ), 3.0)
        setState(TranscriptionState.Done("sample.wav", transcript, "GigaAM"))
        compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.note_select)).performClick()
        compose.onNodeWithTag("reply-2").performClick()
        compose.onNodeWithTag("reply-0").performClick()
        compose.onNodeWithText(context.getString(R.string.note_new)).performClick()
        compose.onNodeWithTag("note-body").assert(hasText("A: First\nA: Third"))
        assertEquals("First Second Third", transcript.text)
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
        setState(TranscriptionState.Done("встреча.mp4", transcript, "GigaAM v4 (RNN-T)"))

        compose.onNodeWithText("встреча.mp4").assertIsDisplayed()
        compose.onNodeWithText("Добрый день.").assertIsDisplayed()
        compose.onNodeWithText("Начнём встречу.").assertIsDisplayed()
        compose.onNodeWithText("0:00 — 0:04").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.transcript_scale_title)).assertIsDisplayed()

        // Действия и сведения о файле перенесены в меню верхней панели.
        compose.onNodeWithContentDescription(context.getString(R.string.result_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.action_share_transcript)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_copy_short)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_export)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.result_details_action)).performClick()

        compose.onNodeWithText(context.getString(R.string.actual_model, "GigaAM v4 (RNN-T)")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.result_summary, 2, 0, 9)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_close)).performClick()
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
                modelLabel = "GigaAM Multilingual (CTC)",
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
        compose.onNodeWithText(context.getString(R.string.actual_model, "GigaAM Multilingual (CTC)")).assertIsDisplayed()
        compose.onNodeWithTag(LIVE_TEXT_TAG).assertIsDisplayed()
        compose.onNodeWithText("Первая фраза уже распознана.").assertIsDisplayed()
    }

    @Test
    fun queueWithoutStreamingShowsModelButNoLiveTextOrHint() {
        setState(
            TranscriptionState.Transcribing(
                fileName = "встреча.m4a",
                modelLabel = "TinyASR (INT4)",
                durationSeconds = 60.0,
                processedSeconds = 5.0,
                partial = "Предыдущая реплика",
            ),
            streaming = false,
        )

        compose.onNodeWithText(context.getString(R.string.actual_model, "TinyASR (INT4)")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.queue_partial_hint)).assertDoesNotExist()
        compose.onNodeWithTag(LIVE_TEXT_TAG).assertDoesNotExist()
    }

    @Test
    fun completedQueueListsFailedFiles() {
        setState(
            TranscriptionState.Done(
                fileName = "третий.wav",
                modelLabel = "GigaAM v3 (CTC)",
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

        compose.onNodeWithContentDescription(context.getString(R.string.action_models)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.action_models)).performClick()

        assertEquals("кнопка должна открывать экран моделей", 1, opened)
    }

    @Test
    fun emptyStateHasSinglePickButtonInBottomRightCorner() {
        setState(TranscriptionState.Empty)

        val files = context.getString(R.string.action_pick_files)
        // Надпись внутри ExtendedFloatingActionButton скрыта от семантики, у
        // кнопки есть только имя доступности — ищем по нему.
        compose.onNodeWithContentDescription(files).assertIsDisplayed()
        // Старая кнопка в теле экрана дублировала плавающую и уводила взгляд
        // от журнала: её быть не должно.
        compose.onNodeWithText(context.getString(R.string.action_pick_file)).assertDoesNotExist()

        val bounds = compose.onNodeWithContentDescription(files).getUnclippedBoundsInRoot()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        // Плавающая кнопка живёт в правом нижнем углу: прижимаем к обоим краям
        // с допуском на отступы Scaffold.
        val gapRight = root.right.value - bounds.right.value
        val gapBottom = root.bottom.value - bounds.bottom.value
        assertTrue("кнопка должна быть справа, зазор $gapRight", gapRight <= 32f)
        assertTrue("кнопка должна быть снизу, зазор $gapBottom", gapBottom <= 32f)
    }

    @Test
    fun recordButtonSitsNextToPickButtonAndStartsRecording() {
        var started = 0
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
                    onRecord = { started += 1 },
                )
            }
        }

        val record = context.getString(R.string.action_record)
        val files = context.getString(R.string.action_pick_files)
        compose.onNodeWithContentDescription(record).assertIsDisplayed()
        compose.onNodeWithContentDescription(files).assertIsDisplayed()

        // Диктофон слева от выбора файла, оба — в правом нижнем углу.
        val recordBounds = compose.onNodeWithContentDescription(record).getUnclippedBoundsInRoot()
        val filesBounds = compose.onNodeWithContentDescription(files).getUnclippedBoundsInRoot()
        assertTrue(
            "диктофон должен быть левее выбора файла",
            recordBounds.right.value <= filesBounds.left.value,
        )

        compose.onNodeWithContentDescription(record).performClick()
        assertEquals("кнопка должна запускать запись", 1, started)
    }

    @Test
    fun recordingScreenShowsTimerAndStopsRecording() {
        val paused = androidx.compose.runtime.mutableStateOf(false)
        var stopped = 0
        var transcribed = 0
        var cancelled = 0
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
                    recording = RecordingState.Recording(fileName = "rec.wav", seconds = 67.0, level = 0.5f, paused = paused.value),
                    onPauseRecording = { paused.value = it },
                    onStopRecording = { stopped += 1 },
                    onStopAndTranscribe = { transcribed += 1 },
                    onCancelRecording = { cancelled += 1 },
                )
            }
        }

        compose.onNodeWithText("1:07").assertIsDisplayed()
        compose.onNodeWithTag(RECORD_LEVEL_TAG).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.bg_pause)).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.bg_paused)).assertIsDisplayed()
        compose.onNodeWithText("1:07").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.bg_resume)).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.recording_live)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.recording_stop_only)).performClick()
        assertEquals(1, stopped)
        assertEquals(0, transcribed)
        compose.onNodeWithText(context.getString(R.string.action_stop_record)).performClick()
        assertEquals(1, transcribed)
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        assertEquals(1, cancelled)
    }

    @Test
    fun recordingFailureOffersWayBack() {
        var dismissed = 0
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
                    recording = RecordingState.Failed("Микрофон занят"),
                    onCancelRecording = { dismissed += 1 },
                )
            }
        }

        compose.onNodeWithText("Микрофон занят").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.action_back)).performClick()
        assertEquals("из ошибки записи должен быть выход", 1, dismissed)
    }

    @Test
    fun backArrowAppearsOnlyWhenThereIsSomewhereToGo() {
        var backs = 0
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
                    onBack = { backs += 1 },
                )
            }
        }

        // На главном экране возвращаться некуда — стрелки нет.
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertDoesNotExist()
    }

    @Test
    fun resultScreenHasBackArrowInsteadOfTextButton() {
        var backs = 0
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = TranscriptionState.Done(
                        fileName = "a.wav",
                        modelLabel = "GigaAM v3 (CTC)",
                        transcript = Transcript(
                            segments = listOf(TranscriptSegment(0.0, 1.0, "Реплика")),
                            durationSeconds = 1.0,
                        ),
                    ),
                    records = emptyList(),
                    opened = null,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    onBack = { backs += 1 },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        assertEquals("стрелка должна возвращать к журналу", 1, backs)
    }
}
