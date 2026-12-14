package dev.dubr1k.gigaam

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import dev.dubr1k.gigaam.recording.RecordingState

/** Last 3.2 s of normalized microphone peaks, never the underlying PCM. */
internal class MicTrace {
    private val peaks = FloatArray(32)
    fun reset() = peaks.fill(0f)
    fun append(level: Float) {
        peaks.copyInto(peaks, startIndex = 1)
        peaks[peaks.lastIndex] = kotlin.math.sqrt(level.coerceIn(0f, 1f))
    }

    fun draw(paused: Boolean): Bitmap {
        val image = Bitmap.createBitmap(320, 80, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (paused) 0xFFFFCA77.toInt() else 0xFFFF6578.toInt()
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
        }
        peaks.forEachIndexed { index, peak ->
            val x = index * 10f + 5f
            val radius = 1f + 35f * peak
            pen.alpha = 84 + 5 * index
            canvas.drawLine(x, 40f - radius, x, 40f + radius, pen)
        }
        return image
    }
}

class RecorderWidget : StudioWidget()

open class StudioWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, render(context, this !is RecorderWidget))
    }

    companion object {
        internal fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            for (provider in listOf(RecorderWidget::class.java, StudioWidget::class.java)) {
                val ids = manager.getAppWidgetIds(ComponentName(context, provider))
                if (ids.isNotEmpty()) manager.updateAppWidget(ids, render(context, provider == StudioWidget::class.java))
            }
        }

        internal fun render(context: Context, wide: Boolean): RemoteViews = with(context) {
            val display = display()
            val state = giga.recording.state.value
            val recording = state as? RecordingState.Recording
            val busy = giga.session.value != null
            val processing = busy && !giga.capturing
            val blocked = busy || giga.recovery.value != null || state !is RecordingState.Idle
            val layout = if (wide) R.layout.widget_studio else R.layout.widget_compact
            RemoteViews(packageName, layout).apply {
                setOnClickPendingIntent(R.id.panel, openApp())
                fun visible(id: Int, show: Boolean) = setViewVisibility(id,
                    if (show) android.view.View.VISIBLE else android.view.View.GONE)
                fun button(id: Int, icon: Int, label: Int, action: android.app.PendingIntent) {
                    setImageViewResource(id, icon)
                    setContentDescription(id, getString(label))
                    setOnClickPendingIntent(id, action)
                }
                val pause = recording?.paused == true
                val caption = when {
                    recording != null -> android.text.format.DateUtils.formatElapsedTime(recording.seconds.toLong())
                    processing -> display.percent?.let { "$it%" } ?: display.title
                    state is RecordingState.Stopping -> getString(R.string.widget_saving)
                    state is RecordingState.Failed -> getString(R.string.bg_open)
                    busy -> getString(R.string.bg_loading)
                    blocked -> display.title
                    wide -> android.text.format.DateUtils.formatElapsedTime(0L)
                    else -> getString(R.string.bg_brand)
                }
                setTextViewText(R.id.status, caption)
                setTextColor(R.id.status, when {
                    pause -> 0xFFFFCA77.toInt()
                    recording != null -> 0xFFFF7888.toInt()
                    else -> 0xFFF9F8FF.toInt()
                })
                if (wide) setTextViewText(R.id.brand, when {
                    recording != null || processing && display.percent != null -> display.title
                    else -> getString(R.string.bg_studio)
                })
                visible(R.id.waveform, !processing)
                visible(R.id.meter, processing)
                if (processing) setProgressBar(R.id.meter, 100, display.percent ?: 0, display.percent == null)
                visible(R.id.second_action, recording != null || wide && (!blocked || processing))
                setInt(R.id.primary_action, "setBackgroundResource",
                    if (blocked && recording == null) R.drawable.bg_secondary else R.drawable.bg_action)
                if (recording != null) {
                    setImageViewBitmap(R.id.waveform, giga.trace.draw(pause))
                    button(R.id.primary_action, R.drawable.deck_stop, R.string.recording_stop_only, control("stop"))
                    if (pause) button(R.id.second_action, R.drawable.deck_resume, R.string.bg_resume, control("resume"))
                    else button(R.id.second_action, R.drawable.deck_pause, R.string.bg_pause, control("pause"))
                } else {
                    setImageViewResource(R.id.waveform, R.drawable.deck_trace)
                    if (blocked) button(R.id.primary_action, R.drawable.deck_open, R.string.bg_open, openApp())
                    else button(R.id.primary_action, R.drawable.deck_record, R.string.bg_record, widgetCapture())
                    if (processing) button(R.id.second_action, R.drawable.deck_cancel, R.string.action_cancel, control("cancel"))
                    else button(R.id.second_action, R.drawable.deck_files, R.string.bg_files, openApp("files"))
                }
            }
        }
    }
}

class RecorderTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            val active = giga.recording.state.value is RecordingState.Recording
            state = when {
                active -> Tile.STATE_ACTIVE
                giga.session.value != null -> Tile.STATE_UNAVAILABLE
                else -> Tile.STATE_INACTIVE
            }
            label = getString(if (active) R.string.recording_stop_only else R.string.bg_tile)
            updateTile()
        }
    }

    // PendingIntent overload was added in API 34. Never call the Intent overload there.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        if (giga.recording.state.value is RecordingState.Recording) {
            giga.recording.stop()
            return
        }
        if (giga.session.value != null) return
        val launch = {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(openApp("record"))
            else startActivityAndCollapse(android.content.Intent(this, MainActivity::class.java)
                .setAction("record").putExtra("access", shortcutKey()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        if (isLocked) unlockAndRun { launch() } else launch()
    }

    companion object {
        fun refresh(context: Context) = requestListeningState(context, ComponentName(context, RecorderTile::class.java))
    }
}
