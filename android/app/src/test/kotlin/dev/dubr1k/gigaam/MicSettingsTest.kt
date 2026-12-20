package dev.dubr1k.gigaam

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.core.media.MicSettings
import dev.dubr1k.gigaam.recording.MicPreferences
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.ui.GigaAmApp
import dev.dubr1k.gigaam.ui.MicSheet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp")
class MicSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun settingsAndPausedLiveOpenMicrophoneControls() {
        val state = mutableStateOf<RecordingState>(RecordingState.Idle)
        var opened = 0
        compose.setContent {
            GigaAmApp(
                state = TranscriptionState.Empty, records = emptyList(), opened = null,
                onPickFile = {}, onOpenRecord = {}, onDeleteRecord = {}, onExport = {},
                onCloseRecord = {}, onReset = {}, recording = state.value, onMicrophone = { opened++ },
            )
        }
        compose.onNodeWithContentDescription(context.getString(R.string.appearance_title)).performClick()
        compose.onNodeWithText(context.getString(R.string.mic_title)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            state.value = RecordingState.Recording("rec", 1.0, 0f, paused = true, liveMode = true)
        }
        compose.onNodeWithContentDescription(context.getString(R.string.mic_title)).performClick()
        compose.runOnIdle { assertEquals(2, opened) }
    }

    @Test fun testButtonStartsPreviewAndUnsupportedRawSourceIsHidden() {
        var clicked = false
        compose.setContent {
            MicSheet(MicSettings(), onChange = {}, onDismiss = {}, rawSupported = false, onTest = { clicked = true })
        }
        compose.onNodeWithText(context.getString(R.string.mic_raw)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.mic_test)).performClick()
        compose.runOnIdle { assertTrue(clicked) }
    }

    @Test fun switchToManualAndResetPersistAcrossReopen() {
        val prefs = MicPreferences(context)
        val settings = mutableStateOf(MicSettings())
        compose.setContent {
            MicSheet(settings.value, onChange = { settings.value = it; prefs.save(it) }, onDismiss = {})
        }
        compose.onNodeWithText(context.getString(R.string.mic_gain_auto)).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(MicPreferences(context).load().autoGain) }
        compose.onNodeWithText(context.getString(R.string.mic_reset)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(MicSettings(), MicPreferences(context).load()) }
    }
}