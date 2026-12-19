package dev.dubr1k.gigaam

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import dev.dubr1k.gigaam.recording.RecordingState
import dev.dubr1k.gigaam.transcription.TranscriptionState
import dev.dubr1k.gigaam.core.diarization.SpeakerStage
import dev.dubr1k.gigaam.ui.formatRecordingTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal const val CHANNEL = "giga-work"
internal const val COMPLETE = 3703
internal const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

internal fun Context.openApp(command: String = "open"): PendingIntent {
    val intent = Intent(this, MainActivity::class.java).setAction(command)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra("access", shortcutKey())
    return PendingIntent.getActivity(this, 0, intent, FLAGS)
}

// Only shortcuts created by the app may issue commands to the exported launcher.
internal fun Context.shortcutKey(): String {
    val prefs = getSharedPreferences("shortcuts", Context.MODE_PRIVATE)
    return prefs.getString("key", null) ?: java.util.UUID.randomUUID().toString().also {
        prefs.edit().putString("key", it).apply()
    }
}

internal fun Context.control(action: String): PendingIntent = PendingIntent.getBroadcast(
    this, 0, Intent(this, Controls::class.java).setAction(action)
        .setData(android.net.Uri.parse("gigaam:session/${giga.session.value}")), FLAGS,
)

class Controls : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.giga
        val token = app.session.value ?: return
        if (intent.dataString != "gigaam:session/$token") return
        if (app.capturing) when (intent.action) {
            "pause" -> app.recording.pause(true)
            "resume" -> app.recording.pause(false)
            "stop" -> app.recording.stop()
        } else if (intent.action == "cancel") app.processing.reset()
    }
}

internal data class Display(val title: String, val detail: String = "", val percent: Int? = null)

internal fun Context.display(): Display {
    val app = giga
    if (app.session.value == null) return Display(getString(if (app.recovery.value != null) R.string.bg_interrupted else R.string.bg_brand))
    if (app.capturing) {
        val state = app.recording.state.value as? RecordingState.Recording
        return Display(getString(if (state?.paused == true) R.string.bg_paused else R.string.recording_live),
            formatRecordingTime(state?.seconds ?: 0.0))
    }
    if (app.processing.cancelling.value) return Display(getString(R.string.bg_cancelling))
    return when (val state = app.processing.state.value) {
        is TranscriptionState.Transcribing -> {
            val stage = state.speakers
            val title = when (stage?.stage) {
                SpeakerStage.LOADING -> R.string.speaker_loading
                SpeakerStage.SEGMENTATION -> R.string.speaker_segments
                SpeakerStage.EMBEDDINGS -> R.string.speaker_features
                SpeakerStage.CLUSTERING -> R.string.speaker_groups
                SpeakerStage.ASSIGNMENT -> R.string.speaker_assign
                null -> if (state.saving) R.string.state_saving else R.string.state_transcribing
            }
            val progress = when {
                state.saving -> null
                stage != null -> if (stage.total > 0) 100 * stage.completed / stage.total else null
                else -> (state.progress * 100).toInt()
            }
            Display(getString(title), getString(R.string.queue_position, state.index, state.total) + " · " + state.modelLabel, progress)
        }
        is TranscriptionState.Decoding -> Display(getString(R.string.state_decoding), getString(R.string.queue_position, state.index, state.total))
        else -> Display(getString(R.string.bg_work))
    }
}

abstract class WorkService : Service() {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager get() = getSystemService(NotificationManager::class.java)!!
    private var lock: PowerManager.WakeLock? = null
    private var token: String? = null
    private val mic get() = this is CaptureService
    private val number get() = if (mic) 3701 else 3702
    private var ticker: Job? = null
    protected var interruptedBySystem = false
        private set
    private var previous: Display? = null

    override fun onBind(intent: Intent?) = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (token != null) return START_NOT_STICKY
        val id = giga.session.value
        if (id == null || intent?.getStringExtra("session") != id || giga.capturing != mic) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        token = id
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.bg_work), NotificationManager.IMPORTANCE_LOW))
        try {
            val notice = notification(display())
            if (Build.VERSION.SDK_INT >= 29) {
                val type = when {
                    mic && Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    mic -> 0
                    Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                    else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }
                startForeground(number, notice, type)
            } else startForeground(number, notice)
            lock = getSystemService(PowerManager::class.java)!!.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GigaAM:work")
                .apply { setReferenceCounted(false) }
            updatePower(true)
        } catch (_: RuntimeException) {
            giga.rejected()
            token = null
            stopSelf()
            return START_NOT_STICKY
        }
        ticker = scope.launch {
            var ticks = 0
            while (isActive) {
                val paused = mic && (giga.recording.state.value as? RecordingState.Recording)?.paused == true
                if (ticks++ % 900 == 0 || paused == (lock?.isHeld == true)) updatePower(!paused)
                val current = display()
                if (current != previous) {
                    runCatching { manager.notify(number, notification(current)) }
                    if (previous == null || previous?.title != current.title) giga.refreshSurfaces()
                    else if (!mic) runCatching { StudioWidget.refresh(this@WorkService) }
                    previous = current
                }
                delay(1000)
            }
        }
        begin()
        return START_NOT_STICKY
    }

    private fun updatePower(active: Boolean) {
        lock?.let { if (active) it.acquire(30 * 60_000L) else if (it.isHeld) it.release() }
    }

    private fun notification(info: Display): Notification {
        val note = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_wave)
            .setContentTitle(info.title).setContentText(listOfNotNull(info.detail, info.percent?.let { "$it%" }).joinToString(" · "))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(openApp())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (mic) {
            val paused = (giga.recording.state.value as? RecordingState.Recording)?.paused == true
            note.addAction(0, getString(if (paused) R.string.bg_resume else R.string.bg_pause), control(if (paused) "resume" else "pause"))
            note.addAction(0, getString(R.string.recording_stop_only), control("stop"))
        } else {
            note.setProgress(100, info.percent ?: 0, info.percent == null)
            note.addAction(0, getString(R.string.action_cancel), control("cancel"))
        }
        return note.build()
    }

    protected abstract fun begin()

    @SuppressLint("MissingPermission")
    protected fun finishWork(message: Int? = null, result: String? = null) {
        if (token == null || token != giga.session.value) return
        token = null
        ticker?.cancel()
        updatePower(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        giga.pending = null
        giga.session.value = null
        giga.refreshSurfaces()
        if (message != null) runCatching {
            manager.notify(COMPLETE, NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_wave)
                .setContentTitle(getString(message)).setAutoCancel(true)
                .setContentIntent(openApp(if (result == null) "open" else "result:$result")).build())
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (!mic) {
            interruptWork()
            finishWork(R.string.bg_interrupted)
        } else stopSelf()
    }

    private fun interruptWork() {
        interruptedBySystem = true
        val app = giga
        app.ready.value = false
        app.processing.interrupted()
        app.scope.launch {
            app.processing.awaitStopped()
            app.recovery.value = withContext(Dispatchers.IO) { app.store.load() }
            app.ready.value = true
            app.refreshSurfaces()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        updatePower(false)
        if (token != null && token == giga.session.value) {
            if (mic) giga.recording.stop() else interruptWork()
            giga.session.value = null
            giga.refreshSurfaces()
        }
        super.onDestroy()
    }
}

class CaptureService : WorkService() {
    override fun begin() {
        giga.trace.reset()
        val live = giga.pendingLiveMode
        giga.pendingLiveMode = false
        giga.recording.start(liveMode = live)
        // Sample actual peaks at the recorder cadence. Only redraw a visible home screen
        // at a bounded rate; never stream audio samples or allocate on the audio thread.
        scope.launch {
            val power = getSystemService(PowerManager::class.java)!!
            var lastPause: Boolean? = null
            var ticks = 0
            while (isActive) {
                val state = giga.recording.state.value as? RecordingState.Recording ?: break
                val transition = lastPause != state.paused
                if (!state.paused && power.isInteractive) giga.trace.append(state.level)
                if (transition || (!state.paused && power.isInteractive && ++ticks >= 4)) {
                    runCatching { StudioWidget.refresh(this@CaptureService) }
                    ticks = 0
                }
                lastPause = state.paused
                delay(100)
            }
        }
        scope.launch {
            giga.recording.state.first { it !is RecordingState.Recording && it !is RecordingState.Stopping }
            giga.trace.reset()
            finishWork()
        }
    }
}

class ProcessingService : WorkService() {
    override fun begin() {
        val queue = giga.pending ?: return finishWork()
        giga.recovery.value = null
        val vm = giga.processing
        val task = vm.execute(queue)
        scope.launch {
            task.join()
            if (interruptedBySystem) return@launch
            val state = vm.state.value
            if (task.isCancelled) {
                withContext(Dispatchers.IO) { giga.store.clear() }
                finishWork()
            } else if (state is TranscriptionState.Done && !state.journalFailed) {
                finishWork(if (state.failed.isEmpty() && state.unlabelled.isEmpty()) R.string.bg_done else R.string.bg_partial, vm.lastResultId)
            } else {
                finishWork(R.string.bg_failed)
            }
        }
    }
}
