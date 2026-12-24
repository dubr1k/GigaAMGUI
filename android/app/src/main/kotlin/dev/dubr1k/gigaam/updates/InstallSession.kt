package dev.dubr1k.gigaam.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.AtomicFile
import androidx.core.util.readText
import androidx.core.util.writeText
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.giga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private fun marker(context: Context) = AtomicFile(File(context.noBackupFilesDir, "update-session"))

internal fun restoredSession(context: Context): Int? {
    val saved = marker(context)
    if (!saved.baseFile.exists()) return null
    val id = try {
        saved.readText().toIntOrNull()
    } catch (_: IOException) {
        null
    }
    if (id != null && context.packageManager.packageInstaller.mySessions.any {
            it.sessionId == id && it.appPackageName == context.packageName
        }) return id
    saved.delete()
    return null
}

internal fun forgetSession(context: Context) = marker(context).delete()

/** Только Android получает доступ к APK. Подтверждение открывает видимая Activity. */
internal suspend fun prepareInstall(context: Context, release: ApkRelease, file: File): Int {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(release.size)
        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
    }
    var created: Int? = null
    try {
        val id = withContext(Dispatchers.IO) {
            require(file.isFile && file.length() == release.size)
            if (file.usableSpace < release.size) throw UpdateFailure(R.string.updates_storage)
            val id = installer.createSession(params)
            created = id
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, release.size).use { output ->
                    file.inputStream().use { input ->
                        require(release.transfer(input, output) { ensureActive() })
                    }
                    session.fsync(output)
                }
            }
            // До commit(), но только после полной проверки и записи APK. Не переносим ID с резервной копией.
            marker(context).writeText(id.toString())
            id
        }
        created = null
        return id
    } finally {
        // В том числе при отмене между последней записью и возвратом на главный поток.
        created?.let {
            forgetSession(context)
            installer.abandonSession(it)
        }
    }
}

internal fun commitInstall(context: Context, id: Int) {
    // Android дописывает статус и Intent подтверждения. Получатель закрыт для других приложений.
    val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    val result = PendingIntent.getBroadcast(context, id, Intent(context, InstallResult::class.java), flags)
    context.packageManager.packageInstaller.openSession(id).use { it.commit(result.intentSender) }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        @Suppress("DEPRECATION")
        val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        context.giga.updates.installResult(id, status, confirmation)
    }
}

internal fun installMessage(status: Int) = when (status) {
    PackageInstaller.STATUS_SUCCESS -> R.string.updates_installed
    PackageInstaller.STATUS_FAILURE_ABORTED -> R.string.updates_cancelled
    PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.updates_blocked
    PackageInstaller.STATUS_FAILURE_CONFLICT -> R.string.updates_conflict
    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.updates_incompatible
    PackageInstaller.STATUS_FAILURE_INVALID -> R.string.updates_invalid
    PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.updates_storage
    else -> R.string.updates_failed
}
