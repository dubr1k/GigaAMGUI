package dev.dubr1k.gigaam

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun privateServicesAndWakeLockAreDeclared() {
        val info = context.packageManager.getPackageInfo(context.packageName,
            PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS)
        for (name in listOf("CaptureService", "ProcessingService")) {
            assertTrue(info.services.orEmpty().any { it.name.endsWith(".$name") && !it.exported })
        }
        assertTrue("android.permission.WAKE_LOCK" in info.requestedPermissions.orEmpty())
    }

    @Test fun widgetLayoutsAndPrivateCommands() {
        val parent = android.widget.FrameLayout(context)
        for (wide in listOf(false, true)) {
            val view = StudioWidget.render(context, wide).apply(context, parent)
            val record = view.findViewById<android.widget.TextView>(R.id.primary_action)
            record.text = context.getString(R.string.recording_stop_only)
            StudioWidget.render(context, wide).reapply(context, view)
            assertEquals(context.getString(R.string.bg_record), record.text.toString())
            assertTrue(record.performClick())
            val intent = org.robolectric.Shadows.shadowOf(context.giga).nextStartedActivity
            assertEquals("record", intent.action)
            assertEquals(context.shortcutKey(), intent.getStringExtra("access"))
            if (wide) {
                assertTrue(view.findViewById<android.view.View>(R.id.second_action).performClick())
                assertEquals("files", org.robolectric.Shadows.shadowOf(context.giga).nextStartedActivity.action)
            }
        }
    }

    @Test fun foregroundJobHoldsPowerAndReleasesItOnTimeout() {
        val app = context.giga
        val token = "test-job"
        app.session.value = token
        app.pending = dev.dubr1k.gigaam.transcription.WorkQueue(
            listOf(dev.dubr1k.gigaam.transcription.QueuedFile(android.net.Uri.parse("content://test/a"), "file")),
            listOf(java.util.UUID.randomUUID().toString()),
            dev.dubr1k.gigaam.transcription.JobModel(dev.dubr1k.gigaam.core.models.ModelCatalog.v4Rnnt), 2,
        )
        app.store.save(checkNotNull(app.pending))
        val controller = org.robolectric.Robolectric.buildService(ProcessingService::class.java).create()
        val service = controller.get()
        service.onStartCommand(android.content.Intent().putExtra("session", token), 0, 1)
        val shadow = org.robolectric.Shadows.shadowOf(service)
        assertTrue(shadow.isLastForegroundNotificationAttached)
        val wake = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()
        assertTrue(wake.isHeld)
        assertEquals(1, shadow.lastForegroundNotification.actions.size)
        service.onTimeout(1, 0)
        assertFalse(wake.isHeld)
        assertNull(app.session.value)
        assertEquals(2, app.store.load()?.speakers)
        controller.destroy()
    }

    class AudioApp : GigaApplication() {
        override fun recorder() = object : dev.dubr1k.gigaam.audio.Recorder {
            private lateinit var file: java.io.File
            override fun start(target: java.io.File) {
                file = target
                dev.dubr1k.gigaam.core.media.WavFileWriter(target).use { it.append(ShortArray(1600)) }
            }
            override fun stop() = file
            override fun cancel() { file.delete() }
            override val seconds = 0.1
            override val level = 0f
            override val isRecording = true
        }
    }

    @Test @Config(application = AudioApp::class)
    fun captureControlsAreBoundToOneSession() {
        val app = context.giga
        app.session.value = "new"
        app.capturing = true
        val controller = org.robolectric.Robolectric.buildService(CaptureService::class.java).create()
        val service = controller.get()
        service.onStartCommand(android.content.Intent().putExtra("session", "new"), 0, 1)
        val note = org.robolectric.Shadows.shadowOf(service).lastForegroundNotification
        assertEquals(2, note.actions.size)
        fun command(action: String, token: String = "new") {
            Controls().onReceive(context, android.content.Intent(action, android.net.Uri.parse("gigaam:session/$token")))
        }
        fun paused() = (app.recording.state.value as dev.dubr1k.gigaam.recording.RecordingState.Recording).paused
        command("stop", "old")
        assertFalse(paused())
        command("pause")
        assertTrue(paused())
        command("resume")
        assertFalse(paused())
        command("stop")
        assertFalse(app.recording.state.value is dev.dubr1k.gigaam.recording.RecordingState.Recording)
        controller.destroy()
    }
}
