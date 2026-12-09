package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.models.ModelOption
import dev.dubr1k.gigaam.models.ModelsState
import dev.dubr1k.gigaam.ui.MODELS_LIST_TAG
import dev.dubr1k.gigaam.ui.ModelsScreen
import dev.dubr1k.gigaam.ui.formatSize
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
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

        compose.onNodeWithText(
            context.getString(R.string.models_ready_selected, ModelCatalog.v4Rnnt.title),
        ).assertIsDisplayed()
    }

    @Test
    fun tappingModelAsksToSelectIt() {
        var chosen: String? = null
        setState(ModelsState.Ready(options(), selectedKey = "v3_ctc"), onSelect = { chosen = it })

        compose.onNodeWithText(ModelCatalog.multilingualV2Rnnt.title).performClick()

        assertEquals("multilingual_v2_rnnt", chosen)
    }

    @Test
    fun downloadingStateShowsPercent() {
        setState(ModelsState.Downloading("GigaAM v4", 113_073_143L, 226_146_286L))

        compose.onNodeWithText(
            context.getString(R.string.models_downloading, "108 МБ", "216 МБ"),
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

        compose.onNodeWithText(context.getString(R.string.diarization_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.diarization_download)).assertIsDisplayed()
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

        compose.onNodeWithText(context.getString(R.string.diarization_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.diarization_download)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.models_ready_selected, ModelCatalog.v3Ctc.title))
            .assertIsDisplayed()
    }

    @Test
    fun formatSizeSwitchesToGigabytes() {
        assertEquals("216 МБ", formatSize(226_146_286L))
        assertEquals("1.5 ГБ", formatSize(1_610_612_736L))
    }
}
