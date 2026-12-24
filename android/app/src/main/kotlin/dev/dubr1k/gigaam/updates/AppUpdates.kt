package dev.dubr1k.gigaam.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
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

internal enum class UpdateStep { Idle, Checking, Loading, Verified, Permission, Preparing, Prepared, Installing, Restoring, Cancelling }

internal data class UpdateState(
    val release: ApkRelease? = null,
    val step: UpdateStep = UpdateStep.Idle,
    val downloaded: Long? = null,
    val message: Int? = null,
    val sessionId: Int? = null,
    val confirmation: Intent? = null,
) {
    val running get() = step != UpdateStep.Idle
    val canCancel get() = running && step != UpdateStep.Installing && step != UpdateStep.Permission &&
        step != UpdateStep.Cancelling
}

/** Общий процесс загрузки переживает смену конфигурации, не удерживает Activity. */
internal class AppUpdates(private val app: GigaApplication) {
    val settings = UpdateSettings(app)
    val state = MutableStateFlow(restoredSession(app)?.let { id ->
        UpdateState(step = UpdateStep.Restoring, sessionId = id, message = R.string.updates_restoring)
    } ?: UpdateState())
    val visible = MutableStateFlow(state.value.step == UpdateStep.Restoring)
    private val client = ApkClient(app)
    private var job: Job? = null

    fun checkNow(background: Boolean) {
        val now = System.currentTimeMillis()
        if (state.value.running || (background && (visible.value || !settings.due(now)))) return
        settings.lastAttempt = now
        start(UpdateState(step = UpdateStep.Checking, message = R.string.updates_checking)) {
            val found = withContext(Dispatchers.IO) { client.latest() }
            if (found == null) {
                state.value = UpdateState(message = R.string.updates_current)
            } else {
                state.value = UpdateState(release = found)
                if (background && found.build != settings.skipped) {
                    visible.value = true
                    if (settings.automatic && settings.download) load(found, install = false)
                }
            }
        }
    }

    fun update() {
        val found = state.value.release ?: return
        if (!state.value.running) start(state.value) { load(found, install = true) }
    }

    private suspend fun load(found: ApkRelease, install: Boolean) {
        val loading = UpdateState(found, UpdateStep.Loading, downloaded = 0)
        state.value = loading
        withContext(Dispatchers.IO) {
            client.download(found) { done ->
                ensureActive()
                state.value = if (done == found.size) {
                    loading.copy(downloaded = null, message = R.string.updates_verifying)
                } else loading.copy(downloaded = done)
            }
        }
        state.value = if (install) UpdateState(found, UpdateStep.Verified)
            else UpdateState(found, message = R.string.updates_ready)
    }

    fun cancel() {
        val current = state.value
        if (!current.canCancel) return
        val active = job
        if (active != null && !active.isCompleted) {
            state.value = UpdateState(current.release, UpdateStep.Cancelling, message = R.string.updates_cancelling)
            active.cancel()
        } else stop(R.string.updates_cancelled)
    }

    fun skip() {
        settings.skipped = state.value.release?.build ?: return
        visible.value = false
    }

    private fun stop(message: Int) {
        val current = state.value
        state.value = UpdateState(release = current.release, message = message)
        current.sessionId?.let {
            forgetSession(app)
            app.packageManager.packageInstaller.abandonSession(it)
        }
    }

    /** Не прерываем системный диалог, пока приложение в фоне. При возврате даём Android доставить ответ. */
    suspend fun awaitRestoredResult() {
        val pending = state.value
        if (pending.step != UpdateStep.Restoring) return
        delay(10_000)
        if (state.value === pending) stop(R.string.updates_interrupted)
    }

    /** Вызывается только при активном окне. После загрузки и настроек заново проверяем занятость. */
    fun proceed(busy: Boolean, permission: (Intent) -> Unit, confirm: (Intent) -> Unit) {
        val current = state.value
        if (current.step != UpdateStep.Verified && current.step != UpdateStep.Prepared && current.confirmation == null) return
        if (busy || app.session.value != null || app.processing.running || app.recording.state.value !is RecordingState.Idle) {
            stop(R.string.updates_busy)
            return
        }
        try {
            if (!app.packageManager.canRequestPackageInstalls()) {
                if (current.step != UpdateStep.Verified) {
                    stop(R.string.updates_permission)
                    return
                }
                state.value = UpdateState(current.release, UpdateStep.Permission, message = R.string.updates_permission)
                try {
                    permission(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", app.packageName, null)))
                } catch (_: ActivityNotFoundException) {
                    permission(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
                }
            } else if (current.confirmation != null) {
                state.value = current.copy(confirmation = null)
                confirm(current.confirmation)
            } else if (current.step == UpdateStep.Prepared) {
                state.value = current.copy(step = UpdateStep.Installing, message = R.string.updates_installing)
                commitInstall(app, checkNotNull(current.sessionId))
            } else {
                val found = checkNotNull(current.release)
                start(UpdateState(found, UpdateStep.Preparing, message = R.string.updates_preparing)) {
                    require(System.currentTimeMillis() / 1000 < found.expires)
                    val id = prepareInstall(app, found, client.target(found))
                    state.value = UpdateState(found, UpdateStep.Prepared, sessionId = id)
                }
            }
        } catch (_: ActivityNotFoundException) {
            stop(R.string.updates_no_installer)
        } catch (_: SecurityException) {
            stop(R.string.updates_blocked)
        } catch (_: IOException) {
            stop(R.string.updates_failed)
        }
    }

    fun permissionReturned(sha: String) {
        val current = state.value
        val allowed = try {
            app.packageManager.canRequestPackageInstalls()
        } catch (_: SecurityException) {
            visible.value = true
            stop(R.string.updates_blocked)
            return
        }
        if (current.step == UpdateStep.Permission && current.release?.sha256 == sha) {
            state.value = if (allowed) {
                UpdateState(current.release, UpdateStep.Verified)
            } else UpdateState(current.release, message = R.string.updates_permission)
        } else if (current.release == null && !current.running) {
            // Android мог завершить процесс в настройках. Не подменяем выбранный APK новым выпуском.
            visible.value = true
            start(UpdateState(step = UpdateStep.Checking, message = R.string.updates_checking)) {
                val found = withContext(Dispatchers.IO) { client.latest() }
                if (found == null || found.sha256 != sha) {
                    state.value = UpdateState(found, message = R.string.updates_changed)
                } else if (allowed) {
                    load(found, install = true)
                } else state.value = UpdateState(found, message = R.string.updates_permission)
            }
        }
    }

    fun installResult(id: Int, status: Int, confirmation: Intent?) {
        val current = state.value
        if (current.sessionId != id || (current.step != UpdateStep.Installing && current.step != UpdateStep.Restoring)) return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (confirmation == null) stop(R.string.updates_no_installer)
            else {
                state.value = current.copy(step = UpdateStep.Installing, confirmation = confirmation, message = R.string.updates_installing)
                visible.value = true
            }
        } else {
            forgetSession(app)
            val retry = current.release.takeUnless { status == PackageInstaller.STATUS_SUCCESS }
            state.value = UpdateState(retry, message = installMessage(status))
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
                val reason = when {
                    e is UpdateFailure -> e.reason
                    e is SecurityException -> R.string.updates_blocked
                    e is IOException && initial.step == UpdateStep.Preparing -> R.string.updates_failed
                    e is FileNotFoundException -> R.string.updates_unpublished
                    e is IOException -> R.string.updates_network
                    else -> R.string.updates_invalid
                }
                state.value = UpdateState(release = state.value.release, message = reason)
            }
        }
    }
}
