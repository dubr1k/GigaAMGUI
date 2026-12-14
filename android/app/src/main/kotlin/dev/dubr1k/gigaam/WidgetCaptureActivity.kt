package dev.dubr1k.gigaam

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.dubr1k.gigaam.recording.RecordingState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

internal fun Context.widgetCapture(): PendingIntent = PendingIntent.getActivity(
    this, 0, android.content.Intent(this, WidgetCaptureActivity::class.java).setAction("widget.record"), FLAGS,
)

/** A visible user gesture starts the microphone; leave the launcher underneath. */
class WidgetCaptureActivity : ComponentActivity() {
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null || intent.action != "widget.record") finish()
    }

    override fun onPause() {
        super.onPause()
        if (handled) finish()
    }

    override fun onResume() {
        super.onResume()
        if (handled || isFinishing) return
        handled = true
        lifecycleScope.launch {
            giga.ready.first { it }
            if (isFinishing || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) ||
                getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked) {
                finish()
                return@launch
            }
            when {
                giga.session.value != null -> Unit
                giga.recovery.value != null || giga.processing.speakerRequest.value != null ||
                    giga.recording.state.value !is RecordingState.Idle -> openApp().send()
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                    openApp("record").send()
                else -> {
                    giga.launchWork()
                    // Keep the user gesture visible until the foreground service has opened the mic.
                    withTimeoutOrNull(3000) {
                        combine(giga.recording.state, giga.session) { state, session ->
                            state !is RecordingState.Idle || session == null
                        }.first { it }
                    }
                }
            }
            finish()
        }
    }
}
