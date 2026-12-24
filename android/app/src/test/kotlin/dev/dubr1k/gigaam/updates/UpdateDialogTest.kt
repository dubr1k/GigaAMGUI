package dev.dubr1k.gigaam.updates

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.dubr1k.gigaam.GigaApplication
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.ui.UpdateDialog
import dev.dubr1k.gigaam.ui.theme.GigaAmTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w360dp-h720dp")
class UpdateDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app: GigaApplication = ApplicationProvider.getApplicationContext()
    private val updates = app.updates
    private val busy = mutableStateOf(false)
    private val manager = shadowOf(app.packageManager)

    private fun show(candidateKey: String) {
        val data = byteArrayOf(1, 2, 3)
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val release = ApkRelease("4.0.0", 4000000, "https://github.com/", data.size.toLong(), hash, "", Long.MAX_VALUE)
        val apk = ApkClient(app).target(release)
        apk.parentFile!!.mkdirs()
        apk.writeBytes(data)
        fun signer(key: String) = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(key))) }
        manager.getInternalMutablePackageInfo(app.packageName).signingInfo = signer("ab")
        manager.setPackageArchiveInfo(apk.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            applicationInfo = ApplicationInfo(app.applicationInfo)
            longVersionCode = release.build
            versionName = release.version
            signingInfo = signer(candidateKey)
        })
        manager.setCanRequestPackageInstalls(false)
        updates.state.value = UpdateState(release)
        updates.visible.value = true
        compose.setContent { MaterialTheme { UpdateDialog(updates, busy.value, resumed = true) } }
    }

    private fun awaitStep(step: UpdateStep) {
        compose.waitUntil(5000) {
            compose.runOnIdle { updates.state.value.step == step || !updates.state.value.running }
        }
        assertEquals(updates.state.value.message?.let(app::getString), step, updates.state.value.step)
    }

    @Test fun updateContinuesAfterGrantAndDisplaysAndroidStorageFailure() {
        busy.value = true
        show("ab")
        val button = compose.onNodeWithText(app.getString(R.string.updates_update))
        button.assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        button.assertIsEnabled().performClick()
        awaitStep(UpdateStep.Permission)
        compose.runOnIdle {
            val activity = shadowOf(compose.activity)
            val settings = activity.nextStartedActivityForResult.intent
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settings.action)
            manager.setCanRequestPackageInstalls(true)
            activity.receiveResult(settings, Activity.RESULT_CANCELED, Intent())
        }
        awaitStep(UpdateStep.Installing)
        compose.runOnIdle {
            val session = app.packageManager.packageInstaller.mySessions.single()
            assertEquals(app.packageName, session.appPackageName)
            assertEquals(session.sessionId, updates.state.value.sessionId)
            // Robolectric не заполняет EXTRA_STATUS при commit(). Воспроизводим ответ Android.
            app.sendBroadcast(Intent(app, InstallResult::class.java).apply {
                putExtra(PackageInstaller.EXTRA_SESSION_ID, session.sessionId)
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_STORAGE)
            })
        }
        compose.onNodeWithText(app.getString(R.string.updates_storage)).performScrollTo().assertIsDisplayed()
        button.assertIsEnabled()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "ru-rRU-w360dp-h720dp-xhdpi")
    @Test fun updateActionFitsInCompactDialog() {
        val release = ApkRelease("4.0.0", 4000000, "https://github.com/", 71_813_355, "a".repeat(64), "", Long.MAX_VALUE)
        updates.state.value = UpdateState(release)
        updates.visible.value = true
        compose.setContent {
            GigaAmTheme(dynamicColor = false) { UpdateDialog(updates, busy = false, resumed = true) }
        }
        compose.onNodeWithText(app.getString(R.string.updates_update)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.updates_close)).assertIsDisplayed()
        compose.runOnIdle {
            val view = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File("build/update-dialog.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun differentSignatureStopsBeforeRequestingPermission() {
        show("cd")
        compose.onNodeWithText(app.getString(R.string.updates_update)).performClick()
        awaitStep(UpdateStep.Idle)
        compose.onNodeWithText(app.getString(R.string.updates_wrong_signer)).performScrollTo().assertIsDisplayed()
        assertNull(shadowOf(compose.activity).nextStartedActivityForResult)
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
    }
}
