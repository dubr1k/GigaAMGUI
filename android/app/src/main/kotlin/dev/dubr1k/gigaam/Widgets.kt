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
class PocketWidget : StudioWidget()
class RibbonWidget : StudioWidget()
class TowerWidget : StudioWidget()

open class StudioWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, render(context, layouts.getValue(javaClass)))
    }

    companion object {
        private val layouts = mapOf(
            RecorderWidget::class.java to R.layout.widget_compact,
            StudioWidget::class.java to R.layout.widget_studio,
            PocketWidget::class.java to R.layout.widget_pocket,
            RibbonWidget::class.java to R.layout.widget_ribbon,
            TowerWidget::class.java to R.layout.widget_tower,
        )

        internal fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            for ((provider, layout) in layouts) {
                val ids = manager.getAppWidgetIds(ComponentName(context, provider))
                if (ids.isNotEmpty()) manager.updateAppWidget(ids, render(context, layout))
            }
        }

        internal fun render(context: Context, layout: Int): RemoteViews = with(context) {
            val pocket = layout == R.layout.widget_pocket
            val files = !pocket && layout != R.layout.widget_compact
            val branded = layout == R.layout.widget_studio || layout == R.layout.widget_tower
            val display = display()
            val state = giga.recording.state.value
            val recording = state as? RecordingState.Recording
            val busy = giga.session.value != null
            val processing = busy && !giga.capturing
            val blocked = busy || giga.recovery.value != null || state !is RecordingState.Idle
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
                    files -> android.text.format.DateUtils.formatElapsedTime(0L)
                    else -> getString(R.string.bg_brand)
                }
                setTextViewText(R.id.status, caption)
                setTextColor(R.id.status, when {
                    pause -> 0xFFFFCA77.toInt()
                    recording != null -> 0xFFFF7888.toInt()
                    else -> 0xFFF9F8FF.toInt()
                })
                if (branded) setTextViewText(R.id.brand, when {
                    recording != null || processing && display.percent != null -> display.title
                    else -> getString(if (layout == R.layout.widget_tower) R.string.bg_tower else R.string.bg_studio)
                })
                visible(R.id.waveform, !processing && !(pocket && recording != null))
                visible(R.id.meter, processing)
                if (processing) setProgressBar(R.id.meter, 100, display.percent ?: 0, display.percent == null)
                visible(R.id.second_action, recording != null || files && (!blocked || processing))
                setInt(R.id.primary_action, "setBackgroundResource",
                    if (blocked && recording == null) R.drawable.bg_secondary else R.drawable.bg_action)
                if (recording != null) {
                    if (!pocket) setImageViewBitmap(R.id.waveform, giga.trace.draw(pause))
                    button(R.id.primary_action, R.drawable.deck_stop, R.string.recording_stop_only, control("stop"))
                    val toggle = control(if (pause) "resume" else "pause")
                    val label = if (pause) R.string.bg_resume else R.string.bg_pause
                    val icon = if (pause) R.drawable.deck_resume else R.drawable.deck_pause
                    if (pocket) {
                        setImageViewResource(R.id.second_action, icon)
                        setOnClickPendingIntent(R.id.time_action, toggle)
                        setContentDescription(R.id.time_action, "$caption · ${getString(label)}")
                    } else button(R.id.second_action, icon, label, toggle)
                } else {
                    if (pocket) {
                        setOnClickPendingIntent(R.id.time_action, openApp())
                        setContentDescription(R.id.time_action, "$caption · ${getString(R.string.bg_open)}")
                    }
                    setImageViewResource(R.id.waveform, R.drawable.deck_trace)
                    if (blocked) button(R.id.primary_action, R.drawable.deck_open, R.string.bg_open, openApp())
                    else button(R.id.primary_action, R.drawable.deck_record, R.string.bg_record, widgetCapture())
                    if (!pocket) {
                        if (processing) button(R.id.second_action, R.drawable.deck_cancel, R.string.action_cancel, control("cancel"))
                        else button(R.id.second_action, R.drawable.deck_files, R.string.bg_files, openApp("files"))
                    }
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
