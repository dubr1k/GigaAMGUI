package dev.dubr1k.gigaam

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import dev.dubr1k.gigaam.recording.RecordingState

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
            val recording = giga.recording.state.value as? RecordingState.Recording
            val busy = giga.session.value != null
            val processing = busy && !giga.capturing
            val layout = if (wide) R.layout.widget_studio else R.layout.widget_compact
            RemoteViews(packageName, layout).apply {
                setOnClickPendingIntent(R.id.panel, openApp())
                val caption = when {
                    recording != null -> if (recording.paused) getString(R.string.bg_paused) + " · " + display.detail else display.detail
                    processing && !wide -> display.percent?.let { "$it%" } ?: display.title
                    else -> display.title + (display.percent?.let { " · $it%" } ?: "")
                }
                setTextViewText(R.id.status, caption)
                when {
                    recording != null && wide -> {
                        setTextViewText(R.id.primary_action, getString(if (recording.paused) R.string.bg_resume else R.string.bg_pause))
                        setOnClickPendingIntent(R.id.primary_action, control(if (recording.paused) "resume" else "pause"))
                    }
                    recording != null -> {
                        setTextViewText(R.id.primary_action, getString(R.string.recording_stop_only))
                        setOnClickPendingIntent(R.id.primary_action, control("stop"))
                    }
                    busy || giga.recovery.value != null -> {
                        setTextViewText(R.id.primary_action, getString(R.string.bg_open))
                        setOnClickPendingIntent(R.id.primary_action, openApp())
                    }
                    else -> {
                        setTextViewText(R.id.primary_action, getString(R.string.bg_record))
                        setOnClickPendingIntent(R.id.primary_action, openApp("record"))
                    }
                }
                if (wide) {
                    setProgressBar(R.id.meter, 100, display.percent ?: 0, processing && display.percent == null)
                    val button = when {
                        recording != null -> R.string.recording_stop_only to control("stop")
                        processing -> R.string.action_cancel to control("cancel")
                        else -> R.string.bg_files to openApp("files")
                    }
                    setTextViewText(R.id.second_action, getString(button.first))
                    setOnClickPendingIntent(R.id.second_action, button.second)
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
