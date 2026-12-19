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

    @Test fun fiveHomeWidgetProviders() {
        val intent = android.content.Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .setPackage(context.packageName)
        val providers = context.packageManager.queryBroadcastReceivers(intent, android.content.pm.PackageManager.GET_META_DATA)
            .map { it.activityInfo }
        assertEquals(setOf("RecorderWidget", "StudioWidget", "PocketWidget", "RibbonWidget", "TowerWidget"),
            providers.map { it.name.substringAfterLast('.') }.toSet())
        providers.forEach {
            assertFalse(it.exported)
            assertNotEquals(0, it.metaData.getInt(android.appwidget.AppWidgetManager.META_DATA_APPWIDGET_PROVIDER))
        }
    }

    @Test fun widgetLayoutsAndPrivateCommands() {
        val parent = android.widget.FrameLayout(context)
        for (layout in listOf(R.layout.widget_compact, R.layout.widget_studio, R.layout.widget_pocket, R.layout.widget_ribbon, R.layout.widget_tower)) {
            val view = StudioWidget.render(context, layout).apply(context, parent)
            assertTrue(view.findViewById<android.view.View>(R.id.primary_action) is android.widget.ImageView)
            val record = view.findViewById<android.view.View>(R.id.primary_action)
            record.contentDescription = context.getString(R.string.recording_stop_only)
            StudioWidget.render(context, layout).reapply(context, view)
            assertEquals(context.getString(R.string.bg_record), record.contentDescription.toString())
            assertTrue(record.performClick())
            val intent = org.robolectric.Shadows.shadowOf(context.giga).nextStartedActivity
            assertEquals("widget.record", intent.action)
            assertFalse(context.packageManager.getActivityInfo(intent.component!!, 0).exported)
            if (layout != R.layout.widget_compact && layout != R.layout.widget_pocket) {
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

    @Test @Config(application = AudioApp::class)
    fun widgetTapStartsCaptureAndReturnsToLauncher() = checkCapture(false)

    @Test @Config(application = AudioApp::class)
    fun ribbonAndPocketControlSharedCapture() = checkCapture(true)

    private fun checkCapture(useRibbon: Boolean) {
        val app = context.giga
        app.ready.value = true
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val host = org.robolectric.Shadows.shadowOf(android.appwidget.AppWidgetManager.getInstance(app))
        val pocket = host.createWidget(PocketWidget::class.java, R.layout.widget_pocket)
        val tower = host.createWidget(TowerWidget::class.java, R.layout.widget_tower)
        val id = if (useRibbon) host.createWidget(RibbonWidget::class.java, R.layout.widget_ribbon)
            else host.createWidget(RecorderWidget::class.java, R.layout.widget_compact)
        val view = host.getViewFor(id)
        assertTrue(view.findViewById<android.view.View>(R.id.primary_action).performClick())
        val launch = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        val activity = org.robolectric.Robolectric.buildActivity(WidgetCaptureActivity::class.java, launch).setup()
        val capture = org.robolectric.Shadows.shadowOf(app).nextStartedService
        assertEquals(CaptureService::class.java.name, capture.component!!.className)
        assertNotNull(app.session.value)
        val controller = org.robolectric.Robolectric.buildService(CaptureService::class.java).create()
        controller.get().onStartCommand(capture, 0, 1)
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofMillis(510))
        assertTrue(activity.get().isFinishing)
        val timer = view.findViewById<android.widget.TextView>(R.id.status)
        val stop = view.findViewById<android.view.View>(R.id.primary_action)
        val toggle = view.findViewById<android.view.View>(R.id.second_action)
        fun refresh() = main.idleFor(java.time.Duration.ofMillis(120))
        assertEquals("01:05", timer.text.toString())
        assertEquals(context.getString(R.string.recording_stop_only), stop.contentDescription)
        assertEquals(android.view.View.VISIBLE, toggle.visibility)
        assertEquals("01:05", host.getViewFor(tower).findViewById<android.widget.TextView>(R.id.status).text.toString())
        val pause = if (useRibbon) host.getViewFor(pocket).findViewById<android.view.View>(R.id.time_action) else toggle
        assertTrue(pause.performClick())
        main.idle()
        refresh()
        assertEquals(context.getString(R.string.bg_resume), toggle.contentDescription)
        assertTrue(toggle.performClick())
        main.idle()
        refresh()
        assertEquals(context.getString(R.string.bg_pause), toggle.contentDescription)
        // Same callback as the in-app button: resume on the other surface.
        app.recording.pause(true)
        refresh()
        assertEquals(context.getString(R.string.bg_resume), toggle.contentDescription)
        assertTrue(toggle.performClick())
        refresh()
        assertFalse((app.recording.state.value as dev.dubr1k.gigaam.recording.RecordingState.Recording).paused)
        assertEquals(capture.getStringExtra("session"), app.session.value)
        assertTrue(stop.performClick())
        main.idle()
        assertFalse(app.recording.state.value is dev.dubr1k.gigaam.recording.RecordingState.Recording)
        controller.destroy()
    }

    @Test fun dismissingRecorderFailureRestoresWidget() {
        val app = context.giga
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val host = org.robolectric.Shadows.shadowOf(android.appwidget.AppWidgetManager.getInstance(app))
        val id = host.createWidget(RecorderWidget::class.java, R.layout.widget_compact)
        fun label() = host.getViewFor(id).findViewById<android.view.View>(R.id.primary_action).contentDescription
        app.recording.reportError("microphone")
        main.idle()
        app.refreshSurfaces()
        assertEquals(context.getString(R.string.bg_open), label())
        app.recording.dismissError()
        main.idle()
        assertEquals(context.getString(R.string.bg_record), label())
    }

    @Test @Config(application = AudioApp::class)
    fun captureNotificationNeverShowsSpeechTextAndWidgetStartsOrdinaryRecording() {
        val app = context.giga
        app.ready.value = true
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        // Запуск с виджета (launchWork без liveMode) остаётся обычной записью.
        app.launchWork()
        val capture = org.robolectric.Shadows.shadowOf(app).nextStartedService
        val controller = org.robolectric.Robolectric.buildService(CaptureService::class.java).create()
        controller.get().onStartCommand(capture, 0, 1)
        val recState = app.recording.state.value as dev.dubr1k.gigaam.recording.RecordingState.Recording
        assertFalse("запись с виджета должна быть обычной, не Live", recState.liveMode)

        val shadow = org.robolectric.Shadows.shadowOf(controller.get())
        val note = shadow.lastForegroundNotification
        val text = (note.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty() +
            " " + note.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty())
        assertFalse("в уведомлении не должно быть текста речи", text.contains("добрый день"))
        app.recording.stop()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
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
            override val seconds = 65.0
            override val level = 0.64f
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
