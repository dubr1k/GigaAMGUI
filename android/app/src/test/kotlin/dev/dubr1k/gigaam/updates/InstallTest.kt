package dev.dubr1k.gigaam.updates

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun installationGrantsOnlyReadAccessToOneApk() {
        // У каждой проверки Robolectric свой cacheDir и экземпляр ContentProvider.
        checkNotNull(context.contentResolver.acquireContentProviderClient("${context.packageName}.fileprovider")).close()
        val file = File(context.cacheDir, "updates/approved.apk").apply {
            parentFile!!.mkdirs()
            writeText("test apk")
        }
        val intent = installIntent(context, file)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals("content", intent.data!!.scheme)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertEquals("test apk", context.contentResolver.openInputStream(intent.data!!)!!.bufferedReader().use { it.readText() })
        assertTrue(runCatching { installIntent(context, File(context.cacheDir, "private.txt")) }.isFailure)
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
        val installed = dev.dubr1k.gigaam.BuildConfig.VERSION_CODE.toLong()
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
