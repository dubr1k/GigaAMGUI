package dev.dubr1k.gigaam.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.edit
import dev.dubr1k.gigaam.GigaApplication
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.recording.RecordingState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.FileNotFoundException
import java.io.IOException

internal class UpdateSettings(context: Context) {
    private val prefs = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)
    var automatic: Boolean
        get() = prefs.getBoolean("auto", false)
        set(v) { prefs.edit { putBoolean("auto", v) } }
    var download: Boolean
        get() = prefs.getBoolean("download", false)
        set(v) { prefs.edit { putBoolean("download", v) } }
    var lastAttempt: Long
        get() = prefs.getLong("last", 0)
        set(v) { prefs.edit { putLong("last", v) } }
    var skipped: Long
        get() = prefs.getLong("skip", 0)
        set(v) { prefs.edit { putLong("skip", v) } }

    fun due(now: Long) = automatic && (lastAttempt <= 0 || lastAttempt > now || now - lastAttempt >= 86_400_000)
}

internal data class UpdateState(
    val release: ApkRelease? = null,
    val running: Boolean = false,
    val downloaded: Long? = null,
    val ready: Boolean = false,
    val message: Int? = null,
)

/** Общий процесс загрузки переживает смену конфигурации, не удерживает Activity. */
internal class AppUpdates(private val app: GigaApplication) {
    val settings = UpdateSettings(app)
    val state = MutableStateFlow(UpdateState())
    val visible = MutableStateFlow(false)
    private val client = ApkClient(app)
    private var job: Job? = null

    fun checkNow(background: Boolean) {
        val now = System.currentTimeMillis()
        if (job?.isActive == true || (background && !settings.due(now))) return
        settings.lastAttempt = now
        start(UpdateState(running = true, message = R.string.updates_checking)) {
            val found = withContext(Dispatchers.IO) { client.latest() }
            if (found == null) {
                state.value = UpdateState(message = R.string.updates_current)
            } else {
                state.value = UpdateState(release = found)
                if (background && found.build != settings.skipped) {
                    visible.value = true
                    if (settings.automatic && settings.download) load(found)
                }
            }
        }
    }

    fun download() {
        val found = state.value.release ?: return
        start(UpdateState(release = found, running = true, downloaded = 0)) { load(found) }
    }

    private suspend fun load(found: ApkRelease) {
        val loading = UpdateState(release = found, running = true, downloaded = 0)
        state.value = loading
        withContext(Dispatchers.IO) {
            client.download(found) { done ->
                ensureActive()
                state.value = loading.copy(downloaded = done)
            }
        }
        state.value = UpdateState(release = found, ready = true, message = R.string.updates_ready)
    }

    fun cancel() { job?.cancel() }

    fun skip() {
        settings.skipped = state.value.release?.build ?: return
        visible.value = false
    }

    fun install() {
        val previous = state.value
        val found = previous.release ?: return
        if (!previous.ready) return
        start(previous.copy(running = true, message = R.string.updates_verifying)) {
            val apk = withContext(Dispatchers.IO) { client.verify(found) }
            if (app.session.value != null || app.processing.running || app.recording.state.value !is RecordingState.Idle) {
                state.value = previous.copy(message = R.string.updates_busy)
                return@start
            }
            val allowed = app.packageManager.canRequestPackageInstalls()
            val intent = if (allowed) installIntent(app, apk) else {
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", app.packageName, null))
            }
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            state.value = previous.copy(message = if (allowed) R.string.updates_ready else R.string.updates_permission)
        }
    }

    private fun start(initial: UpdateState, action: suspend () -> Unit) {
        if (job?.isActive == true) return
        state.value = initial
        job = app.scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                state.value = UpdateState(release = state.value.release, message = R.string.updates_cancelled)
                throw e
            } catch (e: Exception) {
                val reason = when (e) {
                    is FileNotFoundException -> R.string.updates_unpublished
                    is IOException -> R.string.updates_network
                    is android.content.ActivityNotFoundException, is SecurityException -> R.string.updates_no_installer
                    else -> R.string.updates_invalid
                }
                state.value = UpdateState(release = state.value.release, message = reason)
            }
        }
    }
}
