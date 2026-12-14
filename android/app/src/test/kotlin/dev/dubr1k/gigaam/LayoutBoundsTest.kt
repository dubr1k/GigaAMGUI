package dev.dubr1k.gigaam

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasClickAction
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

    private val shownState = androidx.compose.runtime.mutableStateOf<TranscriptionState>(TranscriptionState.Empty)
    private val shownOpened = androidx.compose.runtime.mutableStateOf<HistoryRecord?>(null)
    private val shownRecords = androidx.compose.runtime.mutableStateOf<List<HistoryRecord>>(emptyList())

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
}
