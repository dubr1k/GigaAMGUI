package dev.dubr1k.gigaam

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.ui.MicSheet

@Composable
internal fun MicSettingsRoute(
    giga: GigaApplication,
    modelReady: Boolean,
    canTest: Boolean,
    onDismiss: () -> Unit,
) {
    val vm = giga.recording
    val settings by vm.micSettings.collectAsStateWithLifecycle()
    val recording by vm.state.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val failed by vm.testFailed.collectAsStateWithLifecycle()
    val reading by vm.meter.collectAsStateWithLifecycle()
    val snapshot by vm.liveSnapshot.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stage by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    var denied by remember { mutableStateOf(false) }
    var requested by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        requested = granted
    }
    val available = canTest && recording is RecordingState.Idle
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                requested = false
                vm.stopMicTest()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.stopMicTest()
        }
    }
    LaunchedEffect(requested, stage, available) {
        if (!available) {
            requested = false
            vm.stopMicTest()
        } else if (requested && stage == Lifecycle.State.RESUMED) {
            requested = false
            if (giga.session.value == null && !giga.processing.running) {
                giga.playbackController.pauseForExternalEvent()
                vm.startMicTest(modelReady)
            }
        }
    }
    MicSheet(
        settings = settings,
        onChange = vm::changeMicSettings,
        rawSupported = giga.micPreferences.rawSupported,
        recording = recording !is RecordingState.Idle,
        paused = (recording as? RecordingState.Recording)?.paused == true,
        testing = testing,
        reading = reading,
        modelReady = modelReady,
        preview = snapshot.draft?.text ?: snapshot.confirmed.lastOrNull()?.text,
        error = when {
            denied -> stringResource(R.string.recording_permission_denied)
            available && failed -> stringResource(R.string.recording_mic_unavailable)
            testing && snapshot.warning != null -> stringResource(R.string.mic_error)
            else -> null
        },
        onDismiss = onDismiss,
        onTest = if (!available) null else ({
            denied = false
            when {
                testing -> vm.stopMicTest()
                ContextCompat.checkSelfPermission(giga, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
                    requested = true
                else -> permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }),
    )
}