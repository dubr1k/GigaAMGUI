package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.export.TranscriptExporter
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.RECORD_LIVE_TEXT_TAG
import dev.dubr1k.gigaam.ui.RecordScreen
import dev.dubr1k.gigaam.ui.TRANSCRIPT_LIST_TAG
import dev.dubr1k.gigaam.ui.TRANSCRIPT_SCALE_BUTTON_TAG
import dev.dubr1k.gigaam.ui.TRANSCRIPT_SCALE_RESET_TAG
import dev.dubr1k.gigaam.ui.theme.AccentPalette
import dev.dubr1k.gigaam.ui.theme.AppearanceStore
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import dev.dubr1k.gigaam.ui.transcriptScaleStepTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Акцентные палитры: выбор сохраняется и действительно меняет цвета темы. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class AppearanceTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun explicitAccentDisablesSystemColoursAndResetSurvivesRestart() {
        val store = AppearanceStore(context)
        assertEquals(null, store.accent)
        assertFalse(store.dynamicColor)

        store.dynamicColor = true
        assertTrue(store.dynamicColor)
        store.accent = AccentPalette.OCEAN

        val reread = AppearanceStore(context)
        assertEquals(AccentPalette.OCEAN, reread.accent)
        assertFalse(reread.dynamicColor)
        reread.accent = null
        reread.dynamicColor = true
        assertEquals(null, AppearanceStore(context).accent)
        assertTrue(AppearanceStore(context).dynamicColor)
    }

    @Test
    fun unknownAccentFallsBackToDefault() {
        assertEquals(AccentPalette.Default, AccentPalette.fromKey("нет-такой"))
        assertEquals(AccentPalette.Default, AccentPalette.fromKey(null))
        assertEquals(AccentPalette.CHERRY, AccentPalette.fromKey("cherry"))
    }

    @Test
    fun themeAppliesChosenAccentToPrimaryColour() {
        var primary = androidx.compose.ui.graphics.Color.Unspecified
        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false, accent = AccentPalette.EMERALD) {
                primary = MaterialTheme.colorScheme.primary
            }
        }
        compose.waitForIdle()

        assertEquals(AccentPalette.EMERALD.light, primary)
    }

    @Test
    fun darkThemeUsesLightenedAccent() {
        var primary = androidx.compose.ui.graphics.Color.Unspecified
        compose.setContent {
            GigaAmTheme(darkTheme = true, dynamicColor = false, accent = AccentPalette.SUNSET) {
                primary = MaterialTheme.colorScheme.primary
            }
        }
        compose.waitForIdle()

        assertEquals(AccentPalette.SUNSET.dark, primary)
    }

    @Test
    fun appearanceSheetOpensFromTopBarAndListsPalettes() {
        compose.setContent {
            GigaAmTheme(darkTheme = true, dynamicColor = false, accent = AccentPalette.Default) {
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
                    accent = AccentPalette.Default,
                    dynamicColor = false,
                    dynamicAvailable = true,
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).performClick()

        compose.onNodeWithText(context.getString(R.string.appearance_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.accent_lavender)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.accent_ocean)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.accent_graphite)).assertIsDisplayed()
    }

    @Test
    fun tappingPaletteReportsChosenAccent() {
        val chosen = androidx.compose.runtime.mutableStateOf<AccentPalette?>(null)

        compose.setContent {
            GigaAmTheme(darkTheme = true, dynamicColor = false, accent = AccentPalette.Default) {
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
                    accent = chosen.value,
                    dynamicColor = false,
                    dynamicAvailable = true,
                    onAccentChange = { chosen.value = it },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).performClick()
        // Кружок палитры подписан для диктора: кликаем по подписи, а не по
        // цвету — так тест не зависит от отрисовки.
        compose.onNodeWithContentDescription(context.getString(R.string.accent_emerald)).performClick()

        assertEquals(AccentPalette.EMERALD, chosen.value)
        val systemSwitch = compose.onNodeWithContentDescription(context.getString(R.string.appearance_dynamic))
        systemSwitch.performScrollTo().assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText(context.getString(R.string.appearance_clear_accent)).performScrollTo().performClick()
        systemSwitch.performScrollTo().assertIsEnabled()
    }

    @Test
    fun themeRecalculatesWhenAccentChanges() {
        val accentState = androidx.compose.runtime.mutableStateOf(AccentPalette.LAVENDER)
        var primary = androidx.compose.ui.graphics.Color.Unspecified

        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false, accent = accentState.value) {
                primary = MaterialTheme.colorScheme.primary
            }
        }
        compose.waitForIdle()
        assertEquals(AccentPalette.LAVENDER.light, primary)

        accentState.value = AccentPalette.OCEAN
        compose.waitForIdle()

        // Палитра должна пересобирать схему на лету: иначе выбор цвета
        // сохраняется, но экран не меняется.
        assertEquals("смена акцента обязана менять primary", AccentPalette.OCEAN.light, primary)
    }

    @Test
    fun versionIsShownInSheet() {
        var updatesOpened = false
        compose.setContent {
            GigaAmTheme(darkTheme = true, dynamicColor = false, accent = AccentPalette.Default) {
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
                    accent = AccentPalette.Default,
                    dynamicColor = false,
                    dynamicAvailable = true,
                    versionName = "9.9.9",
                    onUpdates = { updatesOpened = true },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).performClick()

        // Без номера сборки жалоба «ничего не изменилось» неотличима от
        // неустановленного APK.
        compose.onNodeWithText(context.getString(R.string.version_label, "9.9.9"))
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.updates_title)).performScrollTo().performClick()
        compose.runOnIdle { assertTrue(updatesOpened) }
    }

    private fun scaleAfterRestart(percent: Int): Int {
        AppearanceStore(context).transcriptScalePercent = percent
        return AppearanceStore(context).transcriptScalePercent
    }

    private fun resetScale(): Int {
        AppearanceStore(context).resetTranscriptScale()
        return AppearanceStore(context).transcriptScalePercent
    }

    private fun textLayoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(text).fetchSemanticsNode()
        val action = requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)
        assertTrue("не удалось получить TextLayoutResult для «$text»", action(results))
        return results.first()
    }

    @Test
    fun transcriptScalePersistsAcrossRestartAndResets() {
        val store = AppearanceStore(context)
        assertEquals(100, store.transcriptScalePercent)
        assertEquals(125, scaleAfterRestart(125))

        val prefs = context.getSharedPreferences(AppearanceStore.FILE, Context.MODE_PRIVATE)
        assertEquals(125, prefs.getInt(AppearanceStore.KEY_TRANSCRIPT_SCALE_PERCENT, -1))

        AppearanceStore.TRANSCRIPT_SCALE_STEPS.forEach { step ->
            assertEquals(step, scaleAfterRestart(step))
        }

        assertEquals(100, resetScale())
        assertEquals(100, AppearanceStore(context).transcriptScalePercent)
    }

    @Test
    fun invalidAndOutOfRangeTranscriptScaleValuesAreNormalized() {
        assertEquals(85, AppearanceStore.normalizeTranscriptScalePercent(50))
        assertEquals(200, AppearanceStore.normalizeTranscriptScalePercent(300))
        assertEquals(125, AppearanceStore.normalizeTranscriptScalePercent(130))
        assertEquals(150, AppearanceStore.normalizeTranscriptScalePercent(140))
        assertEquals(100, AppearanceStore.normalizeTranscriptScalePercent(0))
        assertEquals(100, AppearanceStore.normalizeTranscriptScalePercent(-50))

        val prefs = context.getSharedPreferences(AppearanceStore.FILE, Context.MODE_PRIVATE)
        prefs.edit().putInt(AppearanceStore.KEY_TRANSCRIPT_SCALE_PERCENT, 999).commit()
        assertEquals(200, AppearanceStore(context).transcriptScalePercent)

        prefs.edit().putInt(AppearanceStore.KEY_TRANSCRIPT_SCALE_PERCENT, 40).commit()
        assertEquals(85, AppearanceStore(context).transcriptScalePercent)

        prefs.edit().putInt(AppearanceStore.KEY_TRANSCRIPT_SCALE_PERCENT, -10).commit()
        assertEquals(100, AppearanceStore(context).transcriptScalePercent)

        prefs.edit().putString(AppearanceStore.KEY_TRANSCRIPT_SCALE_PERCENT, "invalid").commit()
        assertEquals(100, AppearanceStore(context).transcriptScalePercent)
    }

    @Test
    fun appearanceSheetExposesTranscriptScaleAndReset() {
        val scale = mutableIntStateOf(100)
        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false, accent = AccentPalette.Default) {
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
                    transcriptScalePercent = scale.intValue,
                    onTranscriptScaleChange = { scale.intValue = it },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).performClick()
        compose.onNodeWithTag(transcriptScaleStepTag(125)).performScrollTo().performClick()
        assertEquals(125, scale.intValue)

        compose.onNodeWithTag(TRANSCRIPT_SCALE_RESET_TAG).performScrollTo().assertIsEnabled().performClick()
        assertEquals(100, scale.intValue)
        compose.onNodeWithTag(TRANSCRIPT_SCALE_RESET_TAG).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun resultScaleButtonScalesTranscriptRelativeToSystemFontWithoutChangingChromeOrExport() {
        RuntimeEnvironment.setFontScale(1.5f)
        try {
            val scale = mutableIntStateOf(100)
            val transcript = Transcript(
                segments = listOf(TranscriptSegment(0.0, 4.0, "Добрый день.")),
                durationSeconds = 4.0,
            )
            val exportBefore = TranscriptExporter.render(transcript, ExportFormat.TXT, "встреча.mp4")

            compose.setContent {
                GigaAmTheme(darkTheme = false, dynamicColor = false) {
                    GigaAmApp(
                        state = TranscriptionState.Done("встреча.mp4", transcript, "GigaAM v3 (CTC)"),
                        records = emptyList(),
                        opened = null,
                        onPickFile = {},
                        onOpenRecord = {},
                        onDeleteRecord = {},
                        onExport = {},
                        onCloseRecord = {},
                        onReset = {},
                        transcriptScalePercent = scale.intValue,
                        onTranscriptScaleChange = { scale.intValue = it },
                    )
                }
            }
            compose.waitForIdle()

            val baseText = textLayoutOf("Добрый день.")
            val baseChrome = textLayoutOf("встреча.mp4")
            assertEquals(1.5f, baseText.layoutInput.density.fontScale, 0.01f)

            compose.onNodeWithTag(TRANSCRIPT_SCALE_BUTTON_TAG).performClick()
            AppearanceStore.TRANSCRIPT_SCALE_STEPS.forEach { step ->
                compose.onNodeWithTag(transcriptScaleStepTag(step)).assertIsDisplayed()
            }
            compose.onNodeWithTag(transcriptScaleStepTag(150)).performClick()
            compose.waitForIdle()

            val scaledText = textLayoutOf("Добрый день.")
            val scaledChrome = textLayoutOf("встреча.mp4")
            assertEquals(150, scale.intValue)
            assertEquals(1.5f, scaledText.layoutInput.density.fontScale, 0.01f)
            assertEquals(baseText.layoutInput.style.fontSize.value * 1.5f, scaledText.layoutInput.style.fontSize.value, 0.05f)
            assertEquals(baseChrome.layoutInput.style.fontSize.value, scaledChrome.layoutInput.style.fontSize.value, 0.01f)
            assertEquals(exportBefore, TranscriptExporter.render(transcript, ExportFormat.TXT, "встреча.mp4"))

            compose.onNodeWithTag(TRANSCRIPT_SCALE_RESET_TAG).performClick()
            compose.waitForIdle()
            assertEquals(100, scale.intValue)
            assertEquals(baseText.layoutInput.style.fontSize.value, textLayoutOf("Добрый день.").layoutInput.style.fontSize.value, 0.05f)
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun recordScreenScalePickerWorksInAppAndScalesLiveText() {
        val scale = mutableIntStateOf(100)
        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false) {
                GigaAmApp(
                    state = TranscriptionState.Empty,
                    records = emptyList(),
                    opened = null,
                    recording = RecordingState.Recording("rec.wav", 12.0, 0.4f),
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    transcriptScalePercent = scale.intValue,
                    onTranscriptScaleChange = { scale.intValue = it },
                )
            }
        }

        compose.onNodeWithTag(TRANSCRIPT_SCALE_BUTTON_TAG).assertIsDisplayed().performClick()
        compose.onNodeWithTag(transcriptScaleStepTag(175)).performClick()
        assertEquals(175, scale.intValue)
        compose.onNodeWithTag(TRANSCRIPT_SCALE_RESET_TAG).performClick()
        assertEquals(100, scale.intValue)
    }

    @Test
    fun recordScreenLiveLinesScaleAndPreserveParagraph() {
        val scale = mutableIntStateOf(100)
        val lines = List(30) { index -> "Живая строка номер $index для проверки масштаба и прокрутки." }
        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false) {
                RecordScreen(
                    state = RecordingState.Recording("rec.wav", 65.0, 0.5f),
                    onStop = {},
                    onStopAndTranscribe = {},
                    onCancel = {},
                    transcriptScalePercent = scale.intValue,
                    liveLines = lines,
                    liveDraft = "черновик фразы",
                    onTranscriptScaleChange = { scale.intValue = it },
                )
            }
        }
        compose.waitForIdle()

        val baseTimerSize = textLayoutOf("1:05").layoutInput.style.fontSize.value
        val baseLineSize = textLayoutOf(lines[0]).layoutInput.style.fontSize.value

        compose.onNodeWithTag(RECORD_LIVE_TEXT_TAG).performScrollToIndex(12)
        compose.onNodeWithText(lines[12]).assertIsDisplayed()

        compose.onNodeWithTag(TRANSCRIPT_SCALE_BUTTON_TAG).performClick()
        compose.onNodeWithTag(transcriptScaleStepTag(175)).performClick()
        compose.waitForIdle()

        assertEquals(175, scale.intValue)
        compose.onNodeWithText(lines[12]).assertIsDisplayed()
        assertEquals(baseLineSize * 1.75f, textLayoutOf(lines[12]).layoutInput.style.fontSize.value, 0.05f)
        assertEquals(baseTimerSize, textLayoutOf("1:05").layoutInput.style.fontSize.value, 0.01f)

        compose.onNodeWithTag(transcriptScaleStepTag(85)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(lines[12]).assertIsDisplayed()
    }

    @Test
    fun changingTranscriptScalePreservesVisibleParagraph() {
        val scale = mutableIntStateOf(100)
        val segments = List(30) { index ->
            TranscriptSegment(
                startSeconds = index * 3.0,
                endSeconds = (index + 1) * 3.0,
                text = "Абзац $index — проверка удержания позиции чтения при смене размера шрифта.",
            )
        }
        val transcript = Transcript(segments = segments, durationSeconds = 90.0)

        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false) {
                GigaAmApp(
                    state = TranscriptionState.Done("long.mp4", transcript, "GigaAM v3 (CTC)"),
                    records = emptyList(),
                    opened = null,
                    onPickFile = {},
                    onOpenRecord = {},
                    onDeleteRecord = {},
                    onExport = {},
                    onCloseRecord = {},
                    onReset = {},
                    transcriptScalePercent = scale.intValue,
                    onTranscriptScaleChange = { scale.intValue = it },
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag(TRANSCRIPT_LIST_TAG).performScrollToIndex(12)
        compose.onNodeWithText(segments[12].text).assertIsDisplayed()

        listOf(175, 200, 85, 100).forEach { target ->
            scale.intValue = target
            compose.waitForIdle()
            compose.onNodeWithText(segments[12].text).assertIsDisplayed()
        }
    }
}
