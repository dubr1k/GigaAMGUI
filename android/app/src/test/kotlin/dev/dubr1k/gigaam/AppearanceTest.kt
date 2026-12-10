package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.theme.AccentPalette
import dev.dubr1k.gigaam.ui.theme.AppearanceStore
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Акцентные палитры: выбор сохраняется и действительно меняет цвета темы. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class AppearanceTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun storeKeepsAccentAndDynamicFlag() {
        val store = AppearanceStore(context)
        assertEquals(AccentPalette.Default, store.accent)
        assertFalse(store.dynamicColor)

        store.accent = AccentPalette.OCEAN
        store.dynamicColor = true

        val reread = AppearanceStore(context)
        assertEquals(AccentPalette.OCEAN, reread.accent)
        assertTrue(reread.dynamicColor)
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

        compose.onNodeWithText("Aa").performClick()

        compose.onNodeWithText(context.getString(R.string.appearance_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.accent_lavender)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.accent_ocean)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.accent_graphite)).assertIsDisplayed()
    }

    @Test
    fun tappingPaletteReportsChosenAccent() {
        var chosen: AccentPalette? = null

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
                    onAccentChange = { chosen = it },
                )
            }
        }

        compose.onNodeWithText("Aa").performClick()
        // Кружок палитры подписан для диктора: кликаем по подписи, а не по
        // цвету — так тест не зависит от отрисовки.
        compose.onNodeWithContentDescription(context.getString(R.string.accent_emerald)).performClick()

        assertEquals("нажатие на палитру должно менять акцент", AccentPalette.EMERALD, chosen)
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
                )
            }
        }

        compose.onNodeWithText("Aa").performClick()

        // Без номера сборки жалоба «ничего не изменилось» неотличима от
        // неустановленного APK.
        compose.onNodeWithText(context.getString(R.string.version_label, "9.9.9"))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
