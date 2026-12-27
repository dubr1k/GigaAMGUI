package dev.dubr1k.gigaam.ui

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.util.Rational
import android.view.TextureView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.PlaybackUiState
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.TranscriptRange
import kotlin.math.roundToInt

@Stable
internal class VideoWindow(private val activity: ComponentActivity?) {
    var fullscreen by mutableStateOf(false)
    var pip by mutableStateOf(activity?.isInPictureInPictureMode == true)
    val expanded get() = fullscreen || pip
    val canFloat = activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true

    fun float(aspect: Float) {
        val host = activity ?: return
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((aspect.coerceIn(0.42f, 2.38f) * 1000).roundToInt(), 1000)).build()
        val accepted = try {
            host.enterPictureInPictureMode(params)
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!accepted) Toast.makeText(host, R.string.video_pip_unavailable, Toast.LENGTH_LONG).show()
    }
}

@Composable
internal fun rememberVideoWindow(key: String?): VideoWindow {
    val activity = LocalActivity.current as? ComponentActivity
    val video = remember(activity, key) { VideoWindow(activity) }
    if (activity != null && key != null) {
        DisposableEffect(video) {
            val callback = Consumer<PictureInPictureModeChangedInfo> { video.pip = it.isInPictureInPictureMode }
            activity.addOnPictureInPictureModeChangedListener(callback)
            onDispose { activity.removeOnPictureInPictureModeChangedListener(callback) }
        }
        if (video.fullscreen && !video.pip) {
            DisposableEffect(video) {
                val window = activity.window
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                val behavior = bars.systemBarsBehavior
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
                onDispose {
                    bars.systemBarsBehavior = behavior
                    bars.show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
    }
    return video
}

/** Нативная шторка PiP даёт паузу и возобновление без второй копии плеера. */
@Composable
private fun PipControls(controller: TranscriptPlayerController, state: PlaybackUiState) {
    val context = LocalContext.current.applicationContext
    val session = remember(controller) { MediaSession(context, "Transcript") }
    DisposableEffect(session) {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                if (!controller.state.value.isPlaying) controller.togglePlayPause()
            }

            override fun onPause() = controller.pauseForExternalEvent()
        })
        session.isActive = true
        onDispose { session.release() }
    }
    LaunchedEffect(session, state.isPlaying, state.speed) {
        val status = if (state.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val actions = PlaybackState.ACTION_PLAY_PAUSE or
            if (state.isPlaying) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(status, state.positionMs, if (state.isPlaying) state.speed else 0f).build())
    }
}

/**
 * Сам текст всегда в одной позиции дерева Compose. Меняются только размеры его области:
 * BasicTextField, нативное выделение, редактор и LazyListState переживают все режимы.
 */
@Composable
internal fun TranscriptMedia(
    modifier: Modifier,
    fileName: String,
    state: PlaybackUiState?,
    controller: TranscriptPlayerController?,
    window: VideoWindow,
    selection: TranscriptRange?,
    hideControlsForIme: Boolean = false,
    sidePanel: (@Composable () -> Unit)? = null,
    transport: @Composable () -> Unit,
    text: @Composable ColumnScope.() -> Unit,
) {
    val aspect = state?.videoAspect
    val hasVideo = aspect != null && controller != null
    val visible = hasVideo && state.showVideo
    val expanded = visible && window.expanded
    var sizeStep by remember(state?.recordId) { mutableIntStateOf(1) }
    var hidden by remember(expanded) { mutableStateOf(false) }
    val controls = !window.pip && !(if (expanded) hidden else hideControlsForIme)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(window, expanded) {
        // Убираем всплывающее «Копировать» и маркеры выделения поверх полноэкранного видео.
        if (expanded) focus.clearFocus(force = true) else window.fullscreen = false
    }
    if (window.pip && visible) PipControls(checkNotNull(controller), checkNotNull(state))
    val export = if (controller != null && hasVideo) rememberVideoClipAction(controller, fileName) else null
    BackHandler(enabled = window.fullscreen) { window.fullscreen = false }
    LaunchedEffect(visible) { if (!visible) window.fullscreen = false }
    Column(modifier.fillMaxSize().then(if (expanded) Modifier.background(Color.Black) else Modifier)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 540.dp && maxWidth > maxHeight
            val videoWidth = if (!expanded && wide) {
                if (hideControlsForIme) minOf(maxWidth * 0.33f, maxHeight * (aspect ?: 1f))
                else maxWidth * when (sizeStep) { 0 -> 0.32f; 1 -> 0.44f; else -> 0.56f }
            } else maxWidth
            val videoHeight = if (!expanded && !wide) {
                val limit = minOf(maxHeight * (if (hideControlsForIme) 0.32f else 0.56f), maxWidth / (aspect ?: 1f))
                limit * when (sizeStep) { 0 -> 0.74f; 1 -> 1f; else -> 0.52f }
            } else maxHeight
            val start = if (visible && wide) videoWidth else 0.dp
            val top = if (visible && !wide) videoHeight else 0.dp
            val panel = if (sidePanel != null && !expanded) minOf(204.dp, maxWidth * 0.35f) else 0.dp
            if (sidePanel != null && !expanded) {
                Box(Modifier.padding(start = start, top = top).width(panel).fillMaxHeight(),
                    contentAlignment = Alignment.Center) { sidePanel() }
            }
            Column(Modifier.fillMaxSize().then(if (expanded) Modifier.layout { _, _ -> layout(0, 0) {} } else Modifier)
                .padding(start = start + panel, top = top), content = text)
            if (visible) {
                Box(
                    Modifier.size(videoWidth, videoHeight).background(Color.Black).testTag("video-frame")
                        .clickable {
                            if (expanded) hidden = !hidden else controller.togglePlayPause()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView(
                        modifier = Modifier.aspectRatio(checkNotNull(aspect)),
                        factory = { TextureView(it) },
                        onRelease = checkNotNull(controller)::unbindVideo,
                        update = controller::bindVideo,
                    )
                }
            }
        }
        if (controls) {
            if (!expanded && selection != null && state?.sourceAvailable == true && controller != null) {
                SelectionActions(selection, controller, export)
            }
            if (hasVideo) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val mode: @Composable () -> Unit = {
                        VideoModeRow(
                            visible = visible, expanded = expanded, canFloat = window.canFloat,
                            onMode = controller::showVideo,
                            onSize = { sizeStep = (sizeStep + 1) % 3 },
                            onFullscreen = { keyboard?.hide(); window.fullscreen = !window.fullscreen },
                            onFloat = { keyboard?.hide(); window.float(checkNotNull(aspect)) },
                        )
                    }
                    if (maxWidth >= 570.dp) {
                        val modeWidth = minOf(360.dp, maxWidth * 0.49f)
                        Surface(tonalElevation = 3.dp) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.width(modeWidth)) { mode() }
                                Box(Modifier.weight(1f)) { transport() }
                            }
                        }
                    } else {
                        Column { mode(); transport() }
                    }
                }
            } else {
                transport()
            }
        }
    }
}

@Composable
internal fun VideoModeSwitch(visible: Boolean, onMode: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.widthIn(max = 320.dp).selectableGroup().clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 0..1) {
            val video = index == 0
            val active = video == visible
            val bg = if (active) MaterialTheme.colorScheme.primary else Color.Transparent
            val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
            Box(
                Modifier.weight(if (video) 0.40f else 0.60f).heightIn(min = 48.dp)
                    .clip(CircleShape).background(bg).selectable(active, role = Role.Tab) { onMode(video) }
                    .testTag(if (video) "video-mode" else "video-audio-only").padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(if (video) R.string.video_mode else R.string.video_audio_only),
                    style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1,
                    autoSize = TextAutoSize.StepBased(8.sp, 14.sp), overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun VideoModeRow(
    visible: Boolean,
    expanded: Boolean,
    canFloat: Boolean,
    onMode: (Boolean) -> Unit,
    onSize: () -> Unit,
    onFullscreen: () -> Unit,
    onFloat: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            val compact = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.25f
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                if (!expanded) {
                    VideoModeSwitch(visible, onMode, Modifier.weight(1f, fill = false))
                } else {
                    TextButton(onClick = onFullscreen, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.video_inline), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (visible) {
                    if (!expanded && (!compact || !canFloat)) {
                        IconButton(onClick = onSize, modifier = Modifier.testTag("video-resize")) {
                            Icon(AppIcons.Resize, stringResource(R.string.video_resize))
                        }
                    }
                    if (!expanded) {
                        IconButton(onClick = onFullscreen, modifier = Modifier.testTag("video-fullscreen")) {
                            Icon(AppIcons.Fullscreen, stringResource(R.string.video_fullscreen))
                        }
                    }
                    if (canFloat && compact && !expanded) {
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, stringResource(R.string.video_more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.video_resize)) },
                                    onClick = { menu = false; onSize() })
                                DropdownMenuItem(text = { Text(stringResource(R.string.video_pip)) },
                                    onClick = { menu = false; onFloat() })
                            }
                        }
                    } else if (canFloat) {
                        IconButton(onClick = onFloat, modifier = Modifier.testTag("video-pip")) {
                            Icon(AppIcons.PictureInPicture, stringResource(R.string.video_pip))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionActions(
    range: TranscriptRange,
    controller: TranscriptPlayerController,
    export: ((TranscriptRange) -> Unit)?,
) {
    val play = stringResource(R.string.playback_selection)
    val save = stringResource(R.string.video_clip)
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.padding(horizontal = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val label = remember(range) {
                fun time(ms: Long) = "${formatTime(ms / 1000.0)}.${(ms % 1000).toString().padStart(3, '0')}"
                "${time(range.startMs)} – ${time(range.endMs)}"
            }
            TextButton(onClick = { controller.playSelection(range) },
                modifier = Modifier.weight(1f).testTag("play-selection").semantics { contentDescription = play }) {
                Icon(Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text(label, maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 14.sp), overflow = TextOverflow.Ellipsis)
            }
            if (export != null) {
                FilledTonalButton(onClick = { export(range) },
                    modifier = Modifier.testTag("save-video-clip").semantics { contentDescription = save }) {
                    Icon(AppIcons.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("MP4", maxLines = 1)
                }
            }
        }
    }
}
