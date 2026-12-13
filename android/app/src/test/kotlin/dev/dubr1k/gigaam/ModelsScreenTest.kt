package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.models.ModelOption
import dev.dubr1k.gigaam.models.DownloadTitle
import dev.dubr1k.gigaam.models.ModelsState
import dev.dubr1k.gigaam.ui.MODELS_LIST_TAG
import dev.dubr1k.gigaam.ui.ModelsScreen
import dev.dubr1k.gigaam.ui.formatSize
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import dev.dubr1k.gigaam.core.models.ModelVerifier
import dev.dubr1k.gigaam.models.AsrModelPreferences
import dev.dubr1k.gigaam.models.DiarizationPreferences
import dev.dubr1k.gigaam.models.ModelDownloader
import dev.dubr1k.gigaam.models.ModelsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ModelsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun setState(
        state: ModelsState,
        onSelect: (String) -> Unit = {},
        onDownload: () -> Unit = {},
        onDownloadDiarization: () -> Unit = {},
        onDiarizationChange: (Boolean) -> Unit = {},
        onBack: (() -> Unit)? = null,
        tinyLanguage: dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.AUTO,
        onTinyLanguageChange: (dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage) -> Unit = {},
    ) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(
                    state = state,
                    onDownload = onDownload,
                    onRetry = {},
                    onSelect = onSelect,
                    onDownloadDiarization = onDownloadDiarization,
                    onDiarizationChange = onDiarizationChange,
                    onBack = onBack,
                    tinyLanguage = tinyLanguage,
                    onTinyLanguageChange = onTinyLanguageChange,
                )
            }
        }
    }

    private fun options(selected: String = "v3_ctc", installed: Set<String> = emptySet()) =
        ModelCatalog.models.map { spec ->
            ModelOption(spec, installed = spec.key in installed, selected = spec.key == selected)
        }

    @Test
    fun listShowsEveryModelWithNotes() {
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"))

        compose.onNodeWithText(context.getString(R.string.models_title)).assertIsDisplayed()

        // Список прокручиваемый: до последней строки доходим прокруткой,
        // иначе тест проверяет только то, что влезло на экран.
        ModelCatalog.models.forEach { spec ->
            compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(spec.title))
            compose.onNodeWithText(spec.title).assertIsDisplayed()
            compose.onNodeWithText(spec.note).assertIsDisplayed()
        }
    }

    @Test
    fun notInstalledSelectionShowsDownloadButton() {
        setState(ModelsState.Ready(options(selected = "v4_rnnt"), selectedKey = "v4_rnnt"))

        // Список длинный: кнопка загрузки живёт под списком моделей.
        compose.onNodeWithTag(MODELS_LIST_TAG)
            .performScrollToNode(hasText(context.getString(R.string.models_download)))
        compose.onNodeWithText(context.getString(R.string.models_download)).assertIsDisplayed()
    }

    @Test
    fun installedSelectionOffersWorkInsteadOfDownload() {
        setState(
            ModelsState.Ready(
                options(selected = "v4_rnnt", installed = setOf("v4_rnnt")),
                selectedKey = "v4_rnnt",
            ),
        )

        val ready = context.getString(R.string.models_ready_selected, ModelCatalog.v4Rnnt.title)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(ready))
        compose.onNodeWithText(ready).assertIsDisplayed()
    }

    @Test
    fun tappingModelAsksToSelectIt() {
        var chosen: String? = null
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onSelect = { chosen = it })

        val multilingual = ModelCatalog.multilingualV2Rnnt.title
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(multilingual))
        compose.onNodeWithText(multilingual).performClick()

        assertEquals("multilingual_v2_rnnt", chosen)
    }

    @Test
    fun downloadingStateShowsPercent() {
        setState(ModelsState.Downloading(DownloadTitle.Model("GigaAM v4"), 113_073_143L, 226_146_286L))

        compose.onNodeWithText(
            context.getString(
                R.string.models_downloading,
                formatSize(113_073_143L, context.resources),
                formatSize(226_146_286L, context.resources),
            ),
        ).assertIsDisplayed()
    }

    @Test
    fun failedStateShowsMessageAndRetry() {
        setState(ModelsState.Failed("Нет сети"))

        compose.onNodeWithText("Нет сети").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.models_retry)).assertIsDisplayed()
    }

    @Test
    fun speakerModelsOfferDownloadWhenMissing() {
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc", diarizationInstalled = false))

        // Блок спикеров живёт под списком моделей: до него доходим прокруткой.
        val title = context.getString(R.string.diarization_title)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(title))
        compose.onNodeWithText(title).assertIsDisplayed()

        val download = context.getString(R.string.diarization_download)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(download))
        compose.onNodeWithText(download).assertIsDisplayed()
    }

    @Test
    fun v3RnntIsSelectableNextToV3Ctc() {
        var chosen: String? = null
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onSelect = { chosen = it })

        val rnnt = ModelCatalog.v3E2eRnnt.title
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(rnnt))
        compose.onNodeWithText(rnnt).performClick()

        assertEquals("строка новой модели должна выбирать свой ключ", "v3_e2e_rnnt", chosen)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun speakerSettingSurvivesModelRefresh() {
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            val verifier = ModelVerifier(context.filesDir.resolve("models"))
            val vm = ModelsViewModel(
                verifier, ModelDownloader(verifier), AsrModelPreferences(context),
                DiarizationPreferences(context), io = dispatcher,
            )
            for (count in listOf(2, 20, 0)) {
                vm.setSpeakerCount(count)
                vm.refresh()
                dispatcher.scheduler.advanceUntilIdle()
                assertEquals(count, (vm.state.value as ModelsState.Ready).speakerCount)
                assertEquals(count, DiarizationPreferences(context).speakerCount)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun audioImportSelectsAndPersistsTrack() {
        val prefs = AsrModelPreferences(context)
        prefs.audioMode = -1
        val mode = androidx.compose.runtime.mutableIntStateOf(-1)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(
                    state = ModelsState.Ready(options(), "v3_ctc"),
                    onDownload = {}, onRetry = {}, onSelect = {},
                    audioMode = mode.intValue,
                    onAudioModeChange = { prefs.audioMode = it; mode.intValue = it },
                )
            }
        }
        val auto = context.getString(R.string.ff_auto)
        fun choose(label: String, option: String, expected: Int) {
            val button = context.getString(R.string.ff_setting, label)
            compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(button))
            compose.onNodeWithText(button).performClick()
            compose.onNodeWithTag("choice-list").performScrollToNode(hasText(option))
            compose.onNodeWithText(option).performClick()
            assertEquals(expected, AsrModelPreferences(context).audioMode)
        }
        val last = context.getString(R.string.ff_track, 16)
        choose(auto, "FFmpeg", 0)
        choose("FFmpeg", last, 16)
        choose(last, auto, -1)
    }

    @Test
    fun manualSpeakerCountPersistsAndReturnsToAuto() {
        val prefs = DiarizationPreferences(context)
        prefs.speakerCount = 0
        val count = androidx.compose.runtime.mutableIntStateOf(0)
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(
                    state = ModelsState.Ready(options(), "v3_ctc", true, true, count.intValue),
                    onDownload = {}, onRetry = {}, onSelect = {},
                    onSpeakerCountChange = { prefs.speakerCount = it; count.intValue = it },
                )
            }
        }
        val auto = context.getString(R.string.speakers_auto)
        val initial = context.getString(R.string.speakers_count, auto)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(initial))
        compose.onNodeWithText(initial).performClick()
        compose.onNodeWithText("2").performClick()
        compose.onNodeWithText(context.getString(R.string.speakers_count, "2")).assertIsDisplayed().performClick()
        assertEquals(2, DiarizationPreferences(context).speakerCount)
        compose.onNodeWithText(auto).performClick()
        assertEquals(0, prefs.speakerCount)
    }

    @Test
    fun installedSpeakerModelsEnableTheSwitch() {
        var enabled: Boolean? = null
        setState(
            ModelsState.Ready(
                options(selected = "v3_ctc", installed = setOf("v3_ctc")),
                selectedKey = "v3_ctc",
                diarizationInstalled = true,
                diarizationEnabled = false,
            ),
            onDiarizationChange = { enabled = it },
        )

        val diarization = context.getString(R.string.diarization_title)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(diarization))
        compose.onNodeWithText(diarization).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.diarization_download)).assertDoesNotExist()

        val ready = context.getString(R.string.models_ready_selected, ModelCatalog.v3Ctc.title)
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(ready))
        compose.onNodeWithText(ready).assertIsDisplayed()
    }

    @Test
    fun formatSizeSwitchesToGigabytes() {
        assertEquals(
            context.getString(R.string.size_megabytes, "216"),
            formatSize(226_146_286L, context.resources),
        )
        assertEquals(
            context.getString(R.string.size_gigabytes, "1.5"),
            formatSize(1_610_612_736L, context.resources),
        )
    }

    @Test
    fun backArrowReturnsToFiles() {
        var backs = 0
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onBack = { backs += 1 })

        val arrow = context.getString(R.string.action_back_to_files)
        compose.onNodeWithContentDescription(arrow).assertIsDisplayed()
        compose.onNodeWithContentDescription(arrow).performClick()

        assertEquals("стрелка должна возвращать к файлам", 1, backs)
    }

    @Test
    fun mandatoryScreenHasNoBackArrow() {
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onBack = null)

        compose.onNodeWithContentDescription(context.getString(R.string.action_back_to_files))
            .assertDoesNotExist()
    }

    @Test
    fun tinyLanguageIsChosenByChips() {
        var chosen: dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage? = null
        setState(
            ModelsState.Ready(options(), selectedKey = "v3_ctc"),
            tinyLanguage = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.AUTO,
            onTinyLanguageChange = { chosen = it },
        )

        // Блок языка ниже списка моделей: прокручиваем к нему.
        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText("Русский"))
        compose.onNodeWithText("Русский").performClick()

        assertEquals(
            "чип должен выбирать русский язык",
            dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.RUSSIAN,
            chosen,
        )
    }

    @Test
    fun autoLanguageIsDefaultChoice() {
        setState(
            ModelsState.Ready(options(), selectedKey = "v3_ctc"),
            tinyLanguage = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.AUTO,
        )

        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText("Авто"))
        compose.onNodeWithText("Авто").assertIsDisplayed()
    }
}
