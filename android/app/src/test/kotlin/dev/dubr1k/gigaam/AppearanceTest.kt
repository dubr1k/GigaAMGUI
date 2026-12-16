package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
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
}
