@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.dubr1k.gigaam.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.text.translate
import java.io.File

/** Один плеер, один источник времени. Переключение вида не открывает файл заново. */
internal class Media3PlaybackEngine(
    private val context: Context,
    private val fallbackWavProvider: (Uri, Int, String) -> File = { uri, track, id ->
        AudioImport(context).preparePlayableWav(uri, track, id)
    },
) : PlaybackEngine, Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    private var player: ExoPlayer? = null
    private var listener: PlaybackEngine.Listener? = null
    private var source: Uri? = null
    private var audioTrack = 1
    private var recordId = ""
    private var videoFailed = false
    private var showingVideo = false
    private var usingWav = false
    private var preparingWav = false
    private var resumeMs = 0L
    private var playRequested = false
    private var untilMs: Long? = null

    private val poll = object : Runnable {
        override fun run() {
            val p = player ?: return
            val position = p.currentPosition.coerceAtLeast(0L)
            listener?.onPosition(position)
            if (p.isPlaying) {
                val delay = untilMs?.let { ((it - position) / p.playbackParameters.speed).toLong().coerceIn(1L, 50L) }
                main.postDelayed(this, delay ?: 50L)
            }
        }
    }

    override fun setListener(listener: PlaybackEngine.Listener?) {
        this.listener = listener
    }

    override fun open(uri: Uri, audioTrackIndex: Int, recordId: String) {
        source = uri
        audioTrack = audioTrackIndex
        this.recordId = recordId
        val p = ExoPlayer.Builder(context).build()
        player = p
        p.addListener(this)
        // Сначала читаем список потоков. Кодек видео понадобится только при наличии экрана.
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        p.setMediaSource(TranscriptMediaSourceFactory(context, audioTrack).createMediaSource(MediaItem.fromUri(uri)))
        p.prepare()
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (usingWav || tracks.groups.isEmpty()) return
        val video = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
        if (!tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
            startWavFallback(video != null)
            return
        }
        if (video == null || videoFailed) return
        if (!video.isSupported) {
            videoFailed = true
            listener?.onVideoTrack(null, unsupported = true)
            return
        }
        val format = video.getTrackFormat(0)
        listener?.onVideoTrack(videoAspect(format.width, format.height, format.pixelWidthHeightRatio, format.rotationDegrees), false)
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (!showingVideo || videoSize.width <= 0 || videoSize.height <= 0) return
        listener?.onVideoTrack(videoAspect(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio, 0), false)
    }

    override fun setVideoOutput(view: TextureView?) {
        val p = player ?: return
        showingVideo = view != null && !videoFailed && !usingWav
        p.setVideoTextureView(if (showingVideo) view else null)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !showingVideo).build()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        main.removeCallbacks(poll)
        if (isPlaying) main.post(poll)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        val p = player ?: return
        when (playbackState) {
            Player.STATE_READY -> {
                if (!usingWav && !p.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
                    startWavFallback(false)
                    return
                }
                if (p.duration > 0) listener?.onDuration(p.duration)
            }
            Player.STATE_ENDED -> {
                if (!usingWav && p.currentTracks.groups.isEmpty()) {
                    startWavFallback(false)
                    return
                }
                listener?.onPosition(p.currentPosition)
                pause()
            }
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val p = player ?: return
        when {
            showingVideo -> {
                // Если аппаратный декодер отказал, не теряем исправный звук из того же файла.
                videoFailed = true
                setVideoOutput(null)
                listener?.onVideoTrack(null, unsupported = true)
                p.prepare()
            }
            !usingWav -> startWavFallback(videoFailed)
            else -> {
                pause()
                listener?.onError(error.localizedMessage ?: error.errorCodeName)
            }
        }
    }

    /** Прежняя дорожка через локальный декодер, а не первый попавшийся звук из контейнера. */
    private fun startWavFallback(hadVideo: Boolean) {
        val uri = source ?: return
        val p = player ?: return
        if (usingWav) return
        usingWav = true
        preparingWav = true
        resumeMs = p.currentPosition.coerceAtLeast(0L)
        val track = audioTrack
        val cacheId = "${recordId}_${uri.hashCode()}"
        setVideoOutput(null)
        listener?.onVideoTrack(null, hadVideo)
        p.pause()
        p.stop()
        Thread {
            val result = runCatching { fallbackWavProvider(uri, track, cacheId) }
            main.post {
                // Даже та же запись могла закрыться и открыться заново.
                if (player !== p) return@post
                preparingWav = false
                result.onSuccess { file ->
                    p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), resumeMs)
                    p.prepare()
                    if (playRequested) p.play()
                }.onFailure { error ->
                    pause()
                    listener?.onError(error.translate(context, R.string.playback_source_unavailable))
                }
            }
        }.start()
    }

    override fun seekTo(positionMs: Long) {
        untilMs = null
        if (preparingWav) resumeMs = positionMs else player?.seekTo(positionMs)
    }

    override fun play(endMs: Long?) {
        val p = player ?: return
        if (!requestFocus()) {
            listener?.onPlayingChanged(false)
            return
        }
        untilMs = endMs
        playRequested = true
        if (!preparingWav) p.play()
        listener?.onPlayingChanged(true)
    }

    override fun pause() {
        playRequested = false
        player?.let {
            val wasPlaying = it.isPlaying
            it.pause()
            if (wasPlaying) listener?.onPosition(it.currentPosition)
        }
        abandonFocus()
        listener?.onPlayingChanged(false)
    }

    override fun stopAndDetach() {
        main.removeCallbacks(poll)
        player?.let {
            it.removeListener(this)
            it.release()
        }
        player = null
        source = null
        videoFailed = false
        showingVideo = false
        usingWav = false
        preparingWav = false
        playRequested = false
        untilMs = null
        abandonFocus()
    }

    override fun setSpeed(speed: Float) {
        player?.setPlaybackSpeed(speed)
    }

    override fun release() {
        stopAndDetach()
        listener = null
    }

    private fun requestFocus(): Boolean {
        val manager = audioManager ?: return true
        if (focus != null) return true
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }
            .build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focus = request
        return true
    }

    private fun abandonFocus() {
        focus?.let { audioManager?.abandonAudioFocusRequest(it) }
        focus = null
    }
}
