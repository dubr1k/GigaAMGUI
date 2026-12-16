package dev.dubr1k.gigaam

import android.app.Application
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.viewmodel.CreationExtras
import dev.dubr1k.gigaam.audio.MicrophoneRecorder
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
    internal val store by lazy { QueueStore(this) }
    internal val recovery = MutableStateFlow<WorkQueue?>(null)
    internal val savedAudio = MutableStateFlow<File?>(null)
    internal val ready = MutableStateFlow(false)
    internal val session = MutableStateFlow<String?>(null)
    internal var pending: WorkQueue? = null
    internal val trace = MicTrace()
    internal var capturing = false
    internal open fun recorder(): dev.dubr1k.gigaam.audio.Recorder = MicrophoneRecorder()
    internal val recording by lazy {
        RecordingViewModel(recorder(), audioStore,
            onErrorDismissed = ::refreshSurfaces,
            nameFor = { RecordingViewModel.defaultName(it, getString(R.string.recording_name)) })
    }
    private val audioStore by lazy {
        RecordingStore(File(filesDir, "recordings"), File(noBackupFilesDir, "drafts").apply { mkdirs() })
    }
    internal val processing by lazy {
        ProductionTranscriptionViewModel.factory(this).create(
            ProductionTranscriptionViewModel::class.java, CreationExtras.Empty,
        ).also { vm ->
            vm.queueStore = store
            vm.dispatch = { launchWork(it) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            recovery.value = withContext(Dispatchers.IO) {
                dev.dubr1k.gigaam.updates.ApkClient(this@GigaApplication).cleanInstalled(BuildConfig.VERSION_CODE.toLong())
                audioStore.recoverDrafts()
                store.load()
            }
            recording.refreshRecordings()
            ready.value = true
            runCatching { StudioWidget.refresh(this@GigaApplication) }
        }
    }

    internal fun launchWork(queue: WorkQueue? = null) {
        if (!ready.value || session.value != null || processing.running ||
            recording.state.value !is RecordingState.Idle ||
            (recovery.value != null && recovery.value !== queue)) return
        val token = UUID.randomUUID().toString()
        capturing = queue == null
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
