package dev.dubr1k.gigaam

import android.app.Application
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.viewmodel.CreationExtras
import dev.dubr1k.gigaam.audio.Media3PlaybackEngine
import dev.dubr1k.gigaam.audio.MicrophoneRecorder
import dev.dubr1k.gigaam.audio.PlaybackSourceStore
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.recording.*
import dev.dubr1k.gigaam.transcription.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.UUID

internal val Context.giga get() = applicationContext as GigaApplication

/** Activity and services share one session. No Activity reference is retained. */
open class GigaApplication : Application() {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val updates by lazy { dev.dubr1k.gigaam.updates.AppUpdates(this) }
    internal val playbackSources by lazy { PlaybackSourceStore(this) }
    internal val playbackController by lazy {
        val prefs = getSharedPreferences("playback", MODE_PRIVATE)
        TranscriptPlayerController(Media3PlaybackEngine(this), prefs.getBoolean("showVideo", true)) { enabled ->
            prefs.edit().putBoolean("showVideo", enabled).apply()
        }
    }
    internal val store by lazy { QueueStore(this, playbackSources::hasOwnerForUri) }
    internal val recovery = MutableStateFlow<WorkQueue?>(null)
    internal val savedAudio = MutableStateFlow<File?>(null)
    internal val ready = MutableStateFlow(false)
    internal val session = MutableStateFlow<String?>(null)
    internal var pending: WorkQueue? = null
    internal var pendingLiveMode: Boolean = false
    internal val trace = MicTrace()
    internal var capturing = false
    internal val micPreferences by lazy { MicPreferences(this) }
    internal open fun recorder(): dev.dubr1k.gigaam.audio.Recorder = MicrophoneRecorder { recording.micSettings.value.source }
    internal val recording by lazy {
        RecordingViewModel(
            recorder = recorder(),
            initialMicSettings = micPreferences.load(),
            saveMicSettings = micPreferences::save,
            store = audioStore,
            onErrorDismissed = ::refreshSurfaces,
            nameFor = { RecordingViewModel.defaultName(it, getString(R.string.recording_name)) },
            liveRecognizerFactory = { processing.liveWindowRecognizer() },
            onLiveCompleted = { wav, transcript ->
                processing.saveLiveTranscript(wav, transcript)
            },
        )
    }
    private val audioStore by lazy {
        RecordingStore(File(filesDir, "recordings"), File(noBackupFilesDir, "drafts").apply { mkdirs() })
    }
    internal val processing by lazy {
        ProductionTranscriptionViewModel.factory(this, playbackSources).create(
            ProductionTranscriptionViewModel::class.java, CreationExtras.Empty,
        ).also { vm ->
            vm.queueStore = store
            vm.dispatch = { launchWork(it) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            var recoveredDraft: File? = null
            recovery.value = withContext(Dispatchers.IO) {
                dev.dubr1k.gigaam.updates.ApkClient(this@GigaApplication).cleanInstalled(BuildConfig.VERSION_CODE.toLong())
                recoveredDraft = audioStore.recoverDrafts().firstOrNull()
                store.load()
            }
            recording.refreshRecordings()
            if (recoveredDraft != null) {
                // После аварийного завершения предлагаем расшифровать восстановленный WAV без автозапуска микрофона.
                recording.notifyRecoveredDraft(recoveredDraft)
            }
            ready.value = true
            runCatching { StudioWidget.refresh(this@GigaApplication) }
        }
    }

    internal fun launchWork(queue: WorkQueue? = null, liveMode: Boolean = false) {
        if (!ready.value || session.value != null || processing.running ||
            recording.state.value !is RecordingState.Idle ||
            (recovery.value != null && recovery.value !== queue)) return
        recording.stopMicTest()
        val token = UUID.randomUUID().toString()
        capturing = queue == null
        pendingLiveMode = capturing && liveMode
        if (capturing) {
            playbackController.pauseForExternalEvent()
        }
        pending = queue
        session.value = token
        val service = if (capturing) CaptureService::class.java else ProcessingService::class.java
        try {
            checkNotNull(startForegroundService(Intent(this, service).putExtra("session", token)))
        } catch (_: RuntimeException) {
            rejected()
        }
    }

    internal fun rejected() {
        if (capturing) recording.reportError(getString(R.string.bg_denied))
        else Toast.makeText(this, R.string.bg_denied, Toast.LENGTH_LONG).show()
        pending = null
        session.value = null
        refreshSurfaces()
    }

    internal fun discardQueue() {
        ready.value = false
        recovery.value = null
        scope.launch {
            withContext(Dispatchers.IO) { store.clear() }
            ready.value = true
            refreshSurfaces()
        }
    }

    internal fun refreshSurfaces() {
        runCatching { StudioWidget.refresh(this) }
        runCatching { RecorderTile.refresh(this) }
    }
}
