package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.models.ModelOption
import dev.dubr1k.gigaam.models.ModelsState
import dev.dubr1k.gigaam.ui.DELETE_CANCEL_TAG
import dev.dubr1k.gigaam.ui.DELETE_CONFIRM_TAG
import dev.dubr1k.gigaam.ui.DELETE_DIALOG_TAG
import dev.dubr1k.gigaam.ui.DIARIZATION_DELETE_TAG
import dev.dubr1k.gigaam.ui.MODELS_LIST_TAG
import dev.dubr1k.gigaam.ui.ModelsScreen
import dev.dubr1k.gigaam.ui.formatSize
import dev.dubr1k.gigaam.ui.modelDeleteTag
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ModelRemovalScreenTest {

    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var allowRemoval by mutableStateOf(true)

    private fun show(
        installed: Set<String> = emptySet(),
        diarizationInstalled: Boolean = false,
        onSelect: (String) -> Unit = {},
        onRemoveModel: (String) -> Unit = {},
        onRemoveDiarization: () -> Unit = {},
    ) {
        val selected = ModelCatalog.default.key
        val options = ModelCatalog.models.map { spec ->
            ModelOption(spec, installed = spec.key in installed, selected = spec.key == selected)
        }
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(
                    state = ModelsState.Ready(
                        options = options,
                        selectedKey = selected,
                        diarizationInstalled = diarizationInstalled,
                    ),
                    onDownload = {},
                    onRetry = {},
                    onSelect = onSelect,
                    onRemoveModel = onRemoveModel,
                    onRemoveDiarization = onRemoveDiarization,
                    allowRemoval = allowRemoval,
                )
            }
        }
    }

    @Test
    fun installedModelRequiresNamedConfirmationWithoutSelectingAnotherModel() {
        val spec = ModelCatalog.models.first { it.key != ModelCatalog.default.key }
        var selected: String? = null
        val removed = mutableListOf<String>()
        show(
            installed = setOf(spec.key),
            onSelect = { selected = it },
            onRemoveModel = { removed += it },
        )

        compose.onNodeWithTag(MODELS_LIST_TAG).performScrollToNode(hasText(spec.title))
        compose.onNodeWithTag(modelDeleteTag(spec.key)).performClick()
        compose.onNodeWithTag(DELETE_DIALOG_TAG).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.models_delete_title)).assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(
                R.string.models_delete_body,
                spec.title,
                formatSize(ModelCatalog.totalSize(spec.files), context.resources),
            ),
        ).assertIsDisplayed()
        assertEquals(emptyList<String>(), removed)
        assertEquals(null, selected)

        compose.onNodeWithTag(DELETE_CONFIRM_TAG).performClick()
        assertEquals(listOf(spec.key), removed)
        assertEquals(null, selected)
        compose.onNodeWithTag(DELETE_DIALOG_TAG).assertDoesNotExist()
    }

    @Test
    fun cancelDoesNotRemoveModelAndTheActionCanBeOpenedAgain() {
        val spec = ModelCatalog.default
        var removals = 0
        show(installed = setOf(spec.key), onRemoveModel = { removals += 1 })

        compose.onNodeWithTag(modelDeleteTag(spec.key)).performClick()
        compose.onNodeWithTag(DELETE_CANCEL_TAG).performClick()
        compose.onNodeWithTag(DELETE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(0, removals)

        compose.onNodeWithTag(modelDeleteTag(spec.key)).performClick()
        compose.onNodeWithTag(DELETE_CONFIRM_TAG).performClick()
        assertEquals(1, removals)
    }

    @Test
    fun missingModelHasNoDeleteAndRemainsDownloadable() {
        val spec = ModelCatalog.default
        show()

        compose.onNodeWithTag(modelDeleteTag(spec.key)).assertDoesNotExist()
        compose.onNodeWithTag(MODELS_LIST_TAG)
            .performScrollToNode(hasText(context.getString(R.string.models_download)))
        compose.onNodeWithText(context.getString(R.string.models_download)).assertIsDisplayed()
    }

    @Test
    fun installedSpeakerModelsHaveTheirOwnConfirmationAndCancel() {
        var removals = 0
        show(diarizationInstalled = true, onRemoveDiarization = { removals += 1 })

        compose.onNodeWithTag(MODELS_LIST_TAG)
            .performScrollToNode(hasText(context.getString(R.string.diarization_title)))
        compose.onNodeWithTag(DIARIZATION_DELETE_TAG).performClick()
        compose.onNodeWithText(context.getString(R.string.diarization_delete_title)).assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(
                R.string.diarization_delete_body,
                formatSize(ModelCatalog.totalSize(ModelCatalog.diarizationFiles), context.resources),
            ),
        ).assertIsDisplayed()
        compose.onNodeWithTag(DELETE_CANCEL_TAG).performClick()
        assertEquals(0, removals)
        compose.onNodeWithTag(DIARIZATION_DELETE_TAG).performClick()
        compose.onNodeWithTag(DELETE_CONFIRM_TAG).performClick()
        assertEquals(1, removals)
    }

    @Test
    fun missingSpeakerModelsDoNotOfferDeletion() {
        show(diarizationInstalled = false)
        compose.onNodeWithTag(MODELS_LIST_TAG)
            .performScrollToNode(hasText(context.getString(R.string.diarization_title)))
        compose.onNodeWithTag(DIARIZATION_DELETE_TAG).assertDoesNotExist()
    }

    @Test
    fun busyRecordingOrTranscriptionDisablesDeletionAndAnOpenConfirmation() {
        val spec = ModelCatalog.default
        var removals = 0
        show(installed = setOf(spec.key), onRemoveModel = { removals += 1 })

        compose.onNodeWithTag(modelDeleteTag(spec.key)).performClick()
        compose.runOnIdle { allowRemoval = false }
        compose.onNodeWithTag(DELETE_DIALOG_TAG).assertDoesNotExist()
        compose.onNodeWithTag(modelDeleteTag(spec.key)).assertIsNotEnabled()
        assertEquals(0, removals)
    }
}
