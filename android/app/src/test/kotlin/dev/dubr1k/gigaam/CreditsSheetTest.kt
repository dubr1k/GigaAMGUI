package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.CREDITS_DISTRIBUTION_URL
import dev.dubr1k.gigaam.ui.CREDITS_GIGAAM_URL
import dev.dubr1k.gigaam.ui.CREDITS_LICENSES_URL
import dev.dubr1k.gigaam.ui.CREDITS_PROJECT_URL
import dev.dubr1k.gigaam.ui.CREDITS_TINYASR_URL
import dev.dubr1k.gigaam.ui.CREDITS_TINYLID_URL
import dev.dubr1k.gigaam.ui.CreditsSheet
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.theme.AccentPalette
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Лицензии и источники: видны на узком экране, читаются и открываются. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp")
class CreditsSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun creditsListAttributionAndOpensEveryReference() {
        var opened: String? = null
        compose.setContent {
            GigaAmTheme(darkTheme = false, dynamicColor = false, accent = AccentPalette.Default) {
                CreditsSheet(onDismiss = {}, onOpenUrl = { opened = it })
            }
        }

        compose.onNodeWithText(context.getString(R.string.credits_title)).assertIsDisplayed()
        val links = listOf(
            R.string.credits_project_label to CREDITS_PROJECT_URL,
            R.string.credits_build_label to CREDITS_DISTRIBUTION_URL,
            R.string.credits_licenses_label to CREDITS_LICENSES_URL,
            R.string.credits_tinyasr_label to CREDITS_TINYASR_URL,
            R.string.credits_tinylid_label to CREDITS_TINYLID_URL,
            R.string.credits_gigaam_label to CREDITS_GIGAAM_URL,
        )
        links.forEach { (label, url) ->
            compose.onNodeWithText(context.getString(label)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(url)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .performClick()
            assertEquals(url, opened)
        }
        compose.onNodeWithText(context.getString(R.string.credits_gigaam_body))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun creditsOpenFromSettings() {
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
                    accent = AccentPalette.Default,
                    dynamicColor = false,
                    dynamicAvailable = true,
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).performClick()
        compose.onNodeWithText(context.getString(R.string.credits_title))
            .performScrollTo()
            .performClick()

        compose.onNodeWithText(context.getString(R.string.credits_hint)).assertIsDisplayed()
        compose.onNodeWithText(CREDITS_DISTRIBUTION_URL).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(CREDITS_LICENSES_URL).performScrollTo().assertIsDisplayed()
    }
}
