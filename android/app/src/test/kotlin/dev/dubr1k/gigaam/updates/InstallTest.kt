package dev.dubr1k.gigaam.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.BuildConfig
import dev.dubr1k.gigaam.GigaApplication
import dev.dubr1k.gigaam.R
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

// При старте приложение удаляет из кеша APK не новее установленного.
internal fun nextApkRelease(size: Long = 3, sha256: String = "a".repeat(64), notes: String = ""): ApkRelease {
    val (major, minor, patch) = BuildConfig.VERSION_NAME.split('.')
    return ApkRelease(
        "$major.$minor.${patch.toInt() + 1}", BuildConfig.VERSION_CODE + 100L,
        "https://github.com/", size, sha256, notes, Long.MAX_VALUE,
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val updates get() = (context as GigaApplication).updates
    private val release = nextApkRelease()

    @Test fun denialDoesNotLoopAndGrantContinuesOnlyTheRequestedUpdate() {
        val manager = shadowOf(context.packageManager)
        manager.setCanRequestPackageInstalls(false)
        updates.state.value = UpdateState(release, UpdateStep.Verified)
        val requests = mutableListOf<Intent>()
        updates.proceed(false, requests::add) { fail("Asked for install without permission") }
        val intent = requests.single()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:${context.packageName}", intent.dataString)
        updates.permissionReturned(release.sha256)
        updates.proceed(false, requests::add) { fail("Asked after denial") }
        assertEquals(1, requests.size)
        assertEquals(R.string.updates_permission, updates.state.value.message)
        assertFalse(updates.state.value.running)

        updates.state.value = UpdateState(release, UpdateStep.Verified)
        updates.proceed(false, requests::add) { fail() }
        manager.setCanRequestPackageInstalls(true)
        updates.permissionReturned("other")
        assertEquals(UpdateStep.Permission, updates.state.value.step)
        updates.permissionReturned(release.sha256)
        assertEquals(UpdateStep.Verified, updates.state.value.step)
        updates.proceed(true, { fail() }) { fail() }
        assertEquals(R.string.updates_busy, updates.state.value.message)
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test fun missingPerAppSettingsFallsBackToSourcesListAndHandlesNoSettings() {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(false)
        updates.state.value = UpdateState(release, UpdateStep.Verified)
        val requests = mutableListOf<Intent>()
        updates.proceed(false, {
            requests.add(it)
            throw ActivityNotFoundException()
        }) { fail() }
        assertEquals(2, requests.size)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, requests.last().action)
        assertNull(requests.last().data)
        assertFalse(updates.state.value.running)
        assertEquals(R.string.updates_no_installer, updates.state.value.message)
    }

    @Test fun installerConfirmationIsConsumedOnceAndStaleResultsCannotFinishAnUpdate() {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        updates.state.value = UpdateState(release, UpdateStep.Installing, sessionId = 24)
        val pending = Intent("android.test.confirm")
        val launches = mutableListOf<Intent>()
        updates.installResult(23, PackageInstaller.STATUS_SUCCESS, null)
        updates.installResult(24, PackageInstaller.STATUS_PENDING_USER_ACTION, pending)
        repeat(2) { updates.proceed(false, { fail() }, launches::add) }
        assertEquals(listOf(pending), launches)
        updates.installResult(24, PackageInstaller.STATUS_FAILURE_ABORTED, null)
        assertEquals(R.string.updates_cancelled, updates.state.value.message)
        assertEquals(release, updates.state.value.release)
        assertFalse(updates.state.value.running)
    }

    private fun cachedRelease(): ApkRelease {
        val data = byteArrayOf(1, 2, 3)
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val found = release.copy(sha256 = hash)
        val file = ApkClient(context).target(found)
        file.parentFile!!.mkdirs()
        file.writeBytes(data)
        return found
    }

    private fun prepare(found: ApkRelease): Int = runBlocking {
        prepareInstall(context, found, ApkClient(context).target(found))
    }

    @Test fun receiverRestoresOnlyTheCommittedSessionAndDeliversConfirmationOnce() {
        val app = context as GigaApplication
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        val found = cachedRelease()
        val id = prepare(found)
        commitInstall(app, id)
        val other = app.packageManager.packageInstaller.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
            },
        )
        val confirmation = Intent("android.test.confirm")
        fun notify(session: Int, status: Int) = InstallResult().onReceive(app, Intent().apply {
            putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
            putExtra(PackageInstaller.EXTRA_STATUS, status)
            putExtra(Intent.EXTRA_INTENT, confirmation)
        })
        // Первый доступ к app.updates — из получателя, как при холодном старте.
        notify(other, PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertNull(updates.state.value.confirmation)
        notify(id, PackageInstaller.STATUS_PENDING_USER_ACTION)
        assertTrue(updates.visible.value)
        val launches = mutableListOf<Intent>()
        repeat(2) { updates.proceed(false, { fail() }, launches::add) }
        assertEquals(listOf(confirmation), launches)
        notify(id, PackageInstaller.STATUS_FAILURE_ABORTED)
        assertFalse(AppUpdates(app).state.value.running)
        assertNotNull(app.packageManager.packageInstaller.getSessionInfo(other))
    }

    @Test fun abandonedCallbackCannotLeaveTheNextLaunchWaitingOrResurrectCancelledSession() = runTest {
        val app = context as GigaApplication
        val id = prepare(cachedRelease())
        val restarted = AppUpdates(app)
        assertEquals(id, restarted.state.value.sessionId)
        restarted.awaitRestoredResult()
        assertEquals(R.string.updates_interrupted, restarted.state.value.message)
        assertNull(app.packageManager.packageInstaller.getSessionInfo(id))
        val next = prepare(cachedRelease())
        val reopened = AppUpdates(app)
        reopened.cancel()
        reopened.installResult(next, PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("late"))
        assertNull(reopened.state.value.confirmation)
        assertNull(app.packageManager.packageInstaller.getSessionInfo(next))
        assertFalse(AppUpdates(app).visible.value)
    }

    @Test fun cancelAbandonsPreparedSessionButKeepsTheVerifiedCacheForRetry() {
        val found = cachedRelease()
        val file = ApkClient(context).target(found)
        val id = prepare(found)
        updates.state.value = UpdateState(found, UpdateStep.Prepared, sessionId = id)
        assertNotNull(context.packageManager.packageInstaller.getSessionInfo(id))
        updates.cancel()
        assertNull(context.packageManager.packageInstaller.getSessionInfo(id))
        assertTrue(found.matches(file))
        assertFalse(updates.state.value.running)
        assertEquals(R.string.updates_cancelled, updates.state.value.message)
    }

    @Test fun changedApkIsAbandonedBeforeCommit() {
        val file = ApkClient(context).target(release)
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { prepareInstall(context, release, file) }
        }
        assertTrue(context.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test fun checksRequireConsentAndAreThrottled() {
        val prefs = UpdateSettings(context)
        assertFalse(prefs.automatic)
        assertFalse(prefs.due(200000000))
        prefs.automatic = true
        assertTrue(prefs.due(200000000))
        prefs.lastAttempt = 200000000
        val reread = UpdateSettings(context)
        assertFalse(reread.due(200000001))
        assertTrue(reread.due(286400000))
        assertTrue(reread.due(100000000))
        val pem = context.assets.open("release.pem").bufferedReader().use { it.readText() }
        assertEquals("RSA", ReleaseCatalog.key(pem).algorithm)
    }

    // Исключаем параллельную очистку кеша из GigaApplication.onCreate.
    @Config(application = android.app.Application::class)
    @Test fun nextRunCleansOnlyPreviousInstallerAndPartialDownloads() {
        val installed = BuildConfig.VERSION_CODE.toLong()
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val previous = File(directory, "${installed - 1}-${"a".repeat(64)}.apk").apply { writeText("old") }
        val current = File(directory, "$installed-${"c".repeat(64)}.apk").apply { writeText("installed") }
        val future = File(directory, "${installed + 1}-${"b".repeat(64)}.apk").apply { writeText("future") }
        val partial = File(directory, "download-15.part").apply { writeText("part") }
        val other = File(directory, "other.apk").apply { writeText("outside") }
        ApkClient(context).cleanInstalled(installed)
        assertFalse(previous.exists())
        assertFalse(current.exists())
        assertFalse(partial.exists())
        assertTrue(future.exists())
        assertTrue(other.exists())
    }
}
