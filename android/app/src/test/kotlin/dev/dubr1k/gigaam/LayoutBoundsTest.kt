package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.history.HistoryRecord
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.RESULT_MENU_BUTTON_TAG
import dev.dubr1k.gigaam.ui.RecordScreen
import dev.dubr1k.gigaam.ui.TRANSCRIPT_LIST_TAG
import dev.dubr1k.gigaam.ui.TRANSCRIPT_SCALE_BUTTON_TAG
import dev.dubr1k.gigaam.ui.TRANSCRIPT_SCALE_RESET_TAG
import dev.dubr1k.gigaam.ui.theme.AppearanceStore
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import dev.dubr1k.gigaam.ui.transcriptScaleStepTag
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Элементы не должны наезжать друг на друга и вылезать за край экрана — при
 * обычном и увеличенном шрифте. Проверка геометрическая, по фактическим
 * границам после вёрстки.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class LayoutBoundsTest {

    @get:Rule
    val compose = createComposeRule()

    private val record = HistoryRecord(
        id = "rec-1",
        fileName = "длинное-имя-файла-для-проверки-переноса-строк.mp4",
        createdAtMillis = 1_766_000_000_000,
        durationSeconds = 3725.0,
        segments = listOf(
            TranscriptSegment(0.0, 4.0, "Добрый день, начнём встречу с обсуждения плана."),
            TranscriptSegment(4.0, 9.0, "Второй вопрос — сроки и ответственные."),
        ),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val shownState = androidx.compose.runtime.mutableStateOf<TranscriptionState>(TranscriptionState.Empty)
    private val shownOpened = androidx.compose.runtime.mutableStateOf<HistoryRecord?>(null)
    private val shownRecords = androidx.compose.runtime.mutableStateOf<List<HistoryRecord>>(emptyList())
    private val shownScale = mutableIntStateOf(AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT)

    /** setContent в тесте можно вызвать один раз, поэтому состояние переключается снаружи. */
    private fun start() {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                GigaAmApp(
                    state = shownState.value,
                    records = shownRecords.value,
                    opened = shownOpened.value,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    transcriptScalePercent = shownScale.intValue,
                    onTranscriptScaleChange = { shownScale.intValue = it },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun render(state: TranscriptionState, opened: HistoryRecord? = null, records: List<HistoryRecord> = emptyList()) {
        shownState.value = state
        shownOpened.value = opened
        shownRecords.value = records
        compose.waitForIdle()
    }

    private fun rootBounds(): Rect = compose.onRoot().fetchSemanticsNode().boundsInRoot

    /** Один прямоугольник целиком внутри другого — это вложенность, а не наезд. */
    private fun Rect.encloses(other: Rect): Boolean =
        other.left >= left - 1f && other.top >= top - 1f &&
            other.right <= right + 1f && other.bottom <= bottom + 1f

    private fun assertNothingOverlaps(stage: String) {
        val clickable = compose.onAllNodes(hasClickAction())
            .fetchSemanticsNodes()
            .map { it.boundsInRoot }
        assert(clickable.isNotEmpty()) { "$stage: нет ни одного кликабельного элемента — проверка бессмысленна" }

        for (i in clickable.indices) {
            for (j in i + 1 until clickable.size) {
                val a = clickable[i]
                val b = clickable[j]
                val overlap = a.intersect(b)
                val nested = a.encloses(b) || b.encloses(a)
                assert(nested || overlap.width <= 1f || overlap.height <= 1f) {
                    "$stage: элементы перекрываются: $a и $b"
                }
            }
        }
    }

    private fun assertInsideScreen(stage: String) {
        val root = rootBounds()
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes()
            .map { it.boundsInRoot }
        assert(texts.isNotEmpty()) { "$stage: на экране нет текста — проверка бессмысленна" }

        texts.forEach { bounds ->
            assert(bounds.left >= -1f && bounds.right <= root.right + 1f) {
                "$stage: текст выходит за края по горизонтали: $bounds при ширине ${root.right}"
            }
            assert(bounds.top >= -1f && bounds.bottom <= root.bottom + 1f) {
                "$stage: текст выходит за экран по вертикали: $bounds при высоте ${root.bottom}"
            }
        }
    }

    private fun check(stage: String, state: TranscriptionState, opened: HistoryRecord? = null, records: List<HistoryRecord> = emptyList()) {
        render(state, opened, records)
        assertNothingOverlaps(stage)
        assertInsideScreen(stage)
    }

    private val states: List<Pair<String, TranscriptionState>> = listOf(
        "пусто" to TranscriptionState.Empty,
        "декодирование" to TranscriptionState.Decoding("длинное-имя-файла-для-проверки.mkv", "GigaAM v3 (CTC)"),
        "распознавание" to TranscriptionState.Transcribing("интервью.m4a", 600.0, 240.0, "GigaAM Multilingual v2 (RNN-T)"),
        "диаризация" to TranscriptionState.Transcribing(
            "встреча.m4a", 960.0, 960.0, "GigaAM v4 (RNN-T)", index = 2, total = 3,
            partial = "реплика ".repeat(150),
            speakers = dev.dubr1k.gigaam.core.diarization.SpeakerProgress(
                dev.dubr1k.gigaam.core.diarization.SpeakerStage.SEGMENTATION, 110, 191,
            ),
        ),
        "готово" to TranscriptionState.Done(
            "встреча.mp4",
            Transcript(listOf(TranscriptSegment(0.0, 4.5, "Добрый день.")), 4.5),
            "GigaAM v3 (CTC)",
        ),
        "ошибка" to TranscriptionState.Failed("битый.mkv", "В файле нет звуковой дорожки"),
    )

    @Test
    @Config(sdk = [34], qualifiers = "ru-rRU-w360dp-h800dp")
    fun noteControlsFitNarrowScreens() {
        val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
        val dark = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, scale.floatValue),
            ) {
                GigaAmTheme(dynamicColor = false, darkTheme = dark.value) {
                    GigaAmApp(TranscriptionState.Empty, emptyList(), null, onPickFile = {},
                        onOpenRecord = {}, onDeleteRecord = {}, onExport = {}, onCloseRecord = {}, onReset = {})
                }
            }
        }
        compose.onNodeWithTag("notes-open").performClick()
        fun checkPage(page: String) {
            for (factor in listOf(1f, 1.5f, 2f)) for (night in listOf(false, true)) {
                compose.runOnIdle { scale.floatValue = factor; dark.value = night }
                compose.waitForIdle()
                assertNothingOverlaps("$page/$factor/$night")
                assertInsideScreen("$page/$factor/$night")
            }
        }
        checkPage("notes")
        compose.onNodeWithTag("notes-new").assertIsEnabled().performClick()
        compose.onNodeWithTag("note-body").assertIsDisplayed()
        checkPage("editor")
    }

    @Test
    fun elementsDoNotOverlapAtNormalFont() {
        RuntimeEnvironment.setFontScale(1.0f)
        start()
        states.forEach { (stage, state) -> check("журнал/$stage", state, records = listOf(record)) }
        states.forEach { (stage, state) -> check("запись/$stage", state, opened = record) }
    }

    @Test
    fun elementsDoNotOverlapAtLargeFont() {
        RuntimeEnvironment.setFontScale(1.5f)
        start()
        states.forEach { (stage, state) -> check("журнал/$stage", state, records = listOf(record)) }
        states.forEach { (stage, state) -> check("запись/$stage", state, opened = record) }
    }

    @Test
    fun elementsDoNotOverlapAtHugeFont() {
        RuntimeEnvironment.setFontScale(2.0f)
        start()
        states.forEach { (stage, state) -> check("журнал/$stage", state, records = listOf(record)) }
        states.forEach { (stage, state) -> check("запись/$stage", state, opened = record) }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun compactResultHeaderLeavesSpaceForFirstTranscriptLine() {
        RuntimeEnvironment.setFontScale(1.0f)
        start()
        val doneState = TranscriptionState.Done(
            fileName = "встреча.mp4",
            transcript = Transcript(
                segments = listOf(
                    TranscriptSegment(0.0, 4.0, "Добрый день, начнём встречу с обсуждения плана."),
                    TranscriptSegment(4.0, 9.0, "Второй вопрос — сроки и ответственные."),
                ),
                durationSeconds = 9.0,
            ),
            modelLabel = "GigaAM v3 (CTC)",
        )
        render(doneState)
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val listTop = compose.onNodeWithTag(TRANSCRIPT_LIST_TAG).getUnclippedBoundsInRoot().top.value - root.top.value
        val firstRowTop = compose.onNodeWithText("0:00 — 0:04").getUnclippedBoundsInRoot().top.value - root.top.value
        // Было: 289dp до списка и 301dp до первой строки (341dp до текста реплики).
        assert(listTop <= 88f) { "Верхняя шапка слишком высокая: listTop=${listTop}dp (лимит <= 88dp)" }
        assert(firstRowTop <= 88f) {
            "До первой строки стенограммы слишком далеко: firstRowTop=${firstRowTop}dp (лимит <= 88dp)"
        }
        // В верхней панели результата остаются только возврат, имя, Аа, карандаш и меню.
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertIsDisplayed()
        compose.onNodeWithTag(TRANSCRIPT_SCALE_BUTTON_TAG).assertIsDisplayed()
        compose.onNodeWithTag("edit-transcript").assertIsDisplayed()
        compose.onNodeWithTag(RESULT_MENU_BUTTON_TAG).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.action_models)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).assertDoesNotExist()
        assertNothingOverlaps("результат 360x800")
        assertInsideScreen("результат 360x800")

        // То же требование для открытой записи из журнала.
        render(TranscriptionState.Empty, opened = record)
        val openedFirstRowTop = compose.onNodeWithText("0:00 — 0:04").getUnclippedBoundsInRoot().top.value - root.top.value
        assert(openedFirstRowTop <= 88f) {
            "Запись журнала: до первой строки ${openedFirstRowTop}dp (лимит <= 88dp)"
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
    fun compactResultHeaderFirstUtteranceFitsWithin88DpAtDeviceDensity() {
        RuntimeEnvironment.setFontScale(1.0f)
        start()
        val doneState = TranscriptionState.Done(
            fileName = "встреча.mp4",
            transcript = Transcript(
                segments = listOf(
                    TranscriptSegment(0.0, 4.0, "Добрый день, начнём встречу с обсуждения плана."),
                ),
                durationSeconds = 4.0,
            ),
            modelLabel = "GigaAM v3 (CTC)",
        )
        render(doneState)
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val firstRowTop = compose.onNodeWithText("0:00 — 0:04").getUnclippedBoundsInRoot().top.value - root.top.value
        val firstTextTop = compose.onNodeWithText("Добрый день, начнём встречу с обсуждения плана.")
            .getUnclippedBoundsInRoot().top.value - root.top.value
        assert(firstRowTop <= 88f) { "xxhdpi firstRowTop=${firstRowTop}dp > 88dp" }
        assert(firstTextTop <= 88f) { "xxhdpi firstTextTop=${firstTextTop}dp > 88dp" }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun resultSaveAndDiarizationWarningsRemainVisible() {
        RuntimeEnvironment.setFontScale(1.0f)
        start()
        render(
            TranscriptionState.Done(
                fileName = "встреча.mp4",
                transcript = Transcript(
                    segments = listOf(TranscriptSegment(0.0, 4.0, "Добрый день.")),
                    durationSeconds = 4.0,
                ),
                modelLabel = "GigaAM v3 (CTC)",
                completed = 1,
                failed = listOf("битый.wav"),
                unlabelled = listOf("встреча.mp4"),
                journalFailed = true,
            ),
        )
        compose.onNodeWithText(context.getString(R.string.journal_write_failed)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.speakers_missing, "встреча.mp4")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.queue_failed, "битый.wav")).assertIsDisplayed()
        compose.onNodeWithText("Добрый день.").assertIsDisplayed()
        assertNothingOverlaps("предупреждения результата")
        assertInsideScreen("предупреждения результата")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun twoHundredPercentScaleKeepsResultAndControlsAccessibleOnNarrowScreen() {
        RuntimeEnvironment.setFontScale(1.0f)
        shownScale.intValue = 200
        start()
        val diarized = record.copy(
            segments = listOf(
                TranscriptSegment(0.0, 4.0, "Добрый день, начнём встречу с обсуждения плана.", "Спикер с очень длинным именем 1"),
                TranscriptSegment(4.0, 9.0, "Второй вопрос — сроки и ответственные.", "Спикер 2"),
            ),
        )
        render(TranscriptionState.Empty, opened = diarized)
        assertNothingOverlaps("результат 200% на 360dp")
        assertInsideScreen("результат 200% на 360dp")

        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertIsDisplayed()
        compose.onNodeWithTag("edit-transcript").assertIsDisplayed()
        compose.onNodeWithTag(RESULT_MENU_BUTTON_TAG).assertIsDisplayed()
        compose.onNodeWithTag(TRANSCRIPT_SCALE_BUTTON_TAG).assertIsDisplayed().performClick()
        compose.waitForIdle()

        AppearanceStore.TRANSCRIPT_SCALE_STEPS.forEach { step ->
            compose.onNodeWithTag(transcriptScaleStepTag(step)).assertIsDisplayed()
        }
        compose.onNodeWithTag(TRANSCRIPT_SCALE_RESET_TAG).assertIsDisplayed()
        assertNothingOverlaps("шторка Аа на 360dp")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun twoHundredPercentScaleKeepsLiveRecordScreenAccessibleOnNarrowScreen() {
        RuntimeEnvironment.setFontScale(1.0f)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                RecordScreen(
                    state = RecordingState.Recording("запись.wav", 42.0, 0.6f),
                    onStop = {},
                    onStopAndTranscribe = {},
                    onCancel = {},
                    transcriptScalePercent = 200,
                    liveLines = listOf(
                        "Первая подтверждённая фраза с крупным шрифтом на узком экране.",
                        "Вторая фраза проверяет перенос строк без обрезания.",
                    ),
                    liveDraft = "текущий черновик речи",
                    onTranscriptScaleChange = {},
                )
            }
        }
        compose.waitForIdle()
        assertNothingOverlaps("Live запись 200% на 360dp")
        assertInsideScreen("Live запись 200% на 360dp")
        compose.onNodeWithTag(TRANSCRIPT_SCALE_BUTTON_TAG).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.bg_pause)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.recording_stop_only)).assertIsDisplayed()
    }
}
