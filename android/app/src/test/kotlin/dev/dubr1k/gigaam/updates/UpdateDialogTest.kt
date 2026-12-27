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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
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

    private fun show(candidateKey: String, notes: String = "") {
        val data = byteArrayOf(1, 2, 3)
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val release = ApkRelease("4.0.0", 4000000, "https://github.com/", data.size.toLong(), hash, notes, Long.MAX_VALUE)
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
        show("ab", "## Изменения\n\nИсправлено **воспроизведение**.")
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

    private fun showRelease(notes: String) {
        val release = ApkRelease("4.0.0", 4000000, "https://github.com/", 71_813_355, "a".repeat(64), notes, Long.MAX_VALUE)
        updates.state.value = UpdateState(release)
        updates.visible.value = true
        compose.setContent {
            GigaAmTheme(dynamicColor = false) { UpdateDialog(updates, busy = false, resumed = true) }
        }
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun layout(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)(results))
        return results.single()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "ru-rRU-w360dp-h720dp-xhdpi")
    @Test fun updateActionFitsInCompactDialog() {
        showRelease("")
        compose.onNodeWithText(app.getString(R.string.updates_update)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.updates_close)).assertIsDisplayed()
        compose.runOnIdle {
            val view = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File("build/update-dialog.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "ru-rRU-w320dp-h568dp-xhdpi")
    @Test fun bilingualNotesWrapPackagesAndKeepActionsAvailable() {
        val filename = "GigaAM-macos-x86_64-offline-very-long-release-build-name.zip"
        val url = "https://example.org/downloads/$filename"
        showRelease("""
            # Версия

            [Русский](#русский) · [English](#english)

            ## Русский

            3. Сохраните **видео** как `MP4`.
            4. Откройте *файл*.

            - Новый плеер

            > Сохраните оригинал.

            | Платформа | Пакет |
            |---|---|
            | macOS | `$filename` |

            ## English

            Save the original recording.

            ```sh
            echo 'video'
            ```

            <$url>
        """.trimIndent())
        val nav = "Русский · English"
        scrollTo(nav)
        compose.onNodeWithText(nav).performFirstLinkClick { (it.item as? LinkAnnotation.Clickable)?.tag == "#english" }
        compose.onNodeWithText("Save the original recording.").assertIsDisplayed()
        assertTrue(SemanticsProperties.Heading in compose.onNodeWithText("English").fetchSemanticsNode().config)
        assertEquals(FontFamily.Monospace, layout("echo 'video'").layoutInput.style.fontFamily)
        compose.onNodeWithText("RU").performClick()
        compose.onNodeWithText("Русский").assertIsDisplayed()
        compose.onNodeWithText("3.").assertIsDisplayed()
        val spans = layout("Сохраните видео как MP4.").layoutInput.text.spanStyles
        assertTrue(spans.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(spans.any { it.item.fontFamily == FontFamily.Monospace })
        assertTrue(layout("Откройте файл.").layoutInput.text.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
        compose.onNodeWithText("•").assertIsDisplayed()
        assertEquals(FontStyle.Italic, layout("Сохраните оригинал.").layoutInput.style.fontStyle)
        scrollTo(filename)
        compose.onNodeWithText("Пакет").assertIsDisplayed()
        val wrapped = layout(filename)
        assertTrue(wrapped.lineCount > 1)
        assertFalse(wrapped.hasVisualOverflow)
        scrollTo(url)
        assertFalse(layout(url).hasVisualOverflow)
        compose.onNodeWithText(app.getString(R.string.updates_update)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.updates_close)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertFalse(updates.visible.value) }
    }

    @Test fun notesKeepImagesHtmlAndUnsafeLinksInert() {
        showRelease("""
            [Справка](https://example.org/help) [http](http://example.org) [файл](file:///a) [js](javascript:alert(1)) [intent](intent://a) [логин](https://a@example.org) [нет](#missing) ![фото](https://example.org/pixel.png) ![локальное](file:///a) ${'\u202e'}name.apk

            <script>alert('hello')</script>
        """.trimIndent())
        val line = "Справка http файл js intent логин нет фото локальное name.apk"
        scrollTo(line)
        val links = layout(line).layoutInput.text.getLinkAnnotations(0, line.length)
        assertEquals("Справка", links.single().let { line.substring(it.start, it.end) })
        assertNull(shadowOf(app).nextStartedActivity)
        compose.onNodeWithText(line).performFirstLinkClick()
        val opened = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("https://example.org/help", opened.dataString)
        scrollTo("<script>alert('hello')</script>")
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun plainMultilineReleaseKeepsLineBreaks() {
        val notes = "Ускорена обработка\nДобавлен поиск"
        showRelease(notes)
        scrollTo(notes)
        compose.onNodeWithText("EN").assertDoesNotExist()
    }

    @Test fun oversizedTableRemainsReadableAndDoesNotBlockUpdating() {
        val notes = "| A".repeat(32) + "|\n" + "|---".repeat(32) + "|\n" + "| x |\n".repeat(100)
        showRelease(notes)
        compose.onNodeWithText(notes).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.updates_update)).assertIsDisplayed().assertIsEnabled()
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
