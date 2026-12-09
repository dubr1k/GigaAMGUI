package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.models.ModelsState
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

    private fun setState(state: ModelsState) {
        compose.setContent {
            GigaAmTheme(dynamicColor = false) {
                ModelsScreen(state = state, onDownload = {}, onRetry = {})
            }
        }
    }

    @Test
    fun neededStateShowsSizeAndDownloadButton() {
        setState(ModelsState.Needed(totalBytes = 226_146_286L))

        compose.onNodeWithText(context.getString(R.string.models_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.models_download)).assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(R.string.models_needed_body, "216 МБ"),
        ).assertIsDisplayed()
    }

    @Test
    fun downloadingStateShowsPercent() {
        setState(ModelsState.Downloading(downloadedBytes = 113_073_143L, totalBytes = 226_146_286L))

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
    fun formatSizeSwitchesToGigabytes() {
        assertEquals("216 МБ", formatSize(226_146_286L))
        assertEquals("1.5 ГБ", formatSize(1_610_612_736L))
    }
}
