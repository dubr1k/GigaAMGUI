package dev.dubr1k.gigaam.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.asr.PlaybackTarget
import dev.dubr1k.gigaam.core.asr.PlaybackTimeline
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.diarization.ReadingBlock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Абстракция движка воспроизведения: в приложении реализована на Media3
 * ExoPlayer (с запасным декодированием той же дорожки), в unit-тестах —
 * детерминированная заглушка.
 */
interface PlaybackEngine {
    interface Listener {
        fun onPosition(positionMs: Long)
        fun onPlayingChanged(isPlaying: Boolean)
        fun onDuration(durationMs: Long)
        fun onError(reason: String)
    }

    fun setListener(listener: Listener?)

    /**
     * Открыть локальный файл или `content://` URI на конкретной 1-индексной
     * аудиодорожке [audioTrackIndex]. Если дорожку невозможно выбрать напрямую,
     * движок обязан либо декодировать ровно ту же дорожку, либо сообщить ошибку
     * (никогда не подменяя дорожку чужой!).
     */
    fun open(uri: Uri, audioTrackIndex: Int, recordId: String)
    fun seekTo(positionMs: Long)
    fun play()
    fun pause()
    fun stopAndDetach()
    fun setSpeed(speed: Float)
    fun release()
}

data class PlaybackUiState(
    val recordId: String? = null,
    val sourceAvailable: Boolean = false,
    val unavailableReason: UnavailableReason? = null,
    val audioTrackIndex: Int = 1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val activePosition: ActivePosition? = null,
    val isFollowing: Boolean = true,
    val hasWordTimestamps: Boolean = false,
    val errorMessage: String? = null,
    val textAvailable: Boolean = true,
    val followScrollNonce: Int = 0,
) {
    companion object {
        val SPEED_STEPS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    }
}

/**
 * Контроллер синхронного воспроизведения стенограммы на Android.
 *
 * - Переключает источник с обязательным `stopAndDetach()` прежнего файла.
 * - Клик по слову вызывает `seekAndPlay(startMs)` даже с паузы.
 * - Ручная перемотка ползунком двигает позицию без принудительного старта.
 * - Ручная прокрутка отключает слежение до нажатия «К воспроизведению».
 * - Останавливается при уходе с экрана, смене результата, запуске микрофона и
 *   потере аудиофокуса.
 */
class TranscriptPlayerController(
    private val engine: PlaybackEngine,
) {
    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var timeline: PlaybackTimeline = PlaybackTimeline(emptyList())
    private var attachedRecordId: String? = null

    init {
        engine.setListener(object : PlaybackEngine.Listener {
            override fun onPosition(positionMs: Long) {
                val safePos = positionMs.coerceAtLeast(0L)
                val active = timeline.active(safePos)
                _state.value = _state.value.copy(
                    positionMs = safePos,
                    activePosition = active,
                )
            }

            override fun onPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPlaying = isPlaying)
            }

            override fun onDuration(durationMs: Long) {
                if (durationMs > 0L) {
                    _state.value = _state.value.copy(durationMs = durationMs)
                }
            }

            override fun onError(reason: String) {
                _state.value = _state.value.copy(
                    isPlaying = false,
                    errorMessage = reason,
                )
            }
        })
    }

    fun attach(
        recordId: String,
        transcript: Transcript,
        resolvedSource: ResolvedPlaybackSource,
    ) {
        // Всегда сначала останавливаем и отвязываем прежний источник.
        engine.stopAndDetach()
        attachedRecordId = recordId
        timeline = PlaybackTimeline.fromTranscript(transcript)
        val fallbackDuration = (transcript.durationSeconds * 1000.0).toLong().coerceAtLeast(0L)

        when (resolvedSource) {
            is ResolvedPlaybackSource.LocalFile -> {
                val track = resolvedSource.entry.audioTrackIndex.coerceAtLeast(1)
                _state.value = PlaybackUiState(
                    recordId = recordId,
                    sourceAvailable = true,
                    audioTrackIndex = track,
                    durationMs = maxOf(fallbackDuration, resolvedSource.entry.durationMs),
                    speed = _state.value.speed,
                    hasWordTimestamps = timeline.hasWordTimestamps,
                    textAvailable = true,
                )
                engine.open(Uri.fromFile(resolvedSource.file), track, recordId)
                engine.setSpeed(_state.value.speed)
            }

            is ResolvedPlaybackSource.ContentDocument -> {
                val track = resolvedSource.entry.audioTrackIndex.coerceAtLeast(1)
                _state.value = PlaybackUiState(
                    recordId = recordId,
                    sourceAvailable = true,
                    audioTrackIndex = track,
                    durationMs = maxOf(fallbackDuration, resolvedSource.entry.durationMs),
                    speed = _state.value.speed,
                    hasWordTimestamps = timeline.hasWordTimestamps,
                    textAvailable = true,
                )
                engine.open(resolvedSource.uri, track, recordId)
                engine.setSpeed(_state.value.speed)
            }

            is ResolvedPlaybackSource.Unavailable -> {
                _state.value = PlaybackUiState(
                    recordId = recordId,
                    sourceAvailable = false,
                    unavailableReason = resolvedSource.reason,
                    durationMs = fallbackDuration,
                    speed = _state.value.speed,
                    hasWordTimestamps = timeline.hasWordTimestamps,
                    textAvailable = true,
                )
            }
        }
    }

    fun detach() {
        engine.stopAndDetach()
        attachedRecordId = null
        timeline = PlaybackTimeline(emptyList())
        _state.value = PlaybackUiState(speed = _state.value.speed)
    }

    /** Нажатие на слово/фрагмент: переход к `target.startMs` и запуск даже с паузы. */
    fun seekAndPlay(target: PlaybackTarget) {
        val current = _state.value
        if (!current.sourceAvailable || attachedRecordId == null) return
        val startMs = target.startMs.coerceAtLeast(0L)
        engine.seekTo(startMs)
        engine.play()
        _state.value = current.copy(
            positionMs = startMs,
            activePosition = timeline.active(startMs),
            isPlaying = true,
            errorMessage = null,
        )
    }

    fun onBlockTap(block: ReadingBlock, utf16Offset: Int) {
        val target = block.targetAtUtf16(utf16Offset) ?: return
        seekAndPlay(target)
    }

    fun onSegmentWordClick(segmentId: Int, wordIndex: Int?) {
        val target = timeline.target(segmentId, wordIndex) ?: return
        seekAndPlay(target)
    }

    /** Обычная перемотка ползунком: меняет позицию, не запуская паузу насильно. */
    fun seekTo(positionMs: Long) {
        val current = _state.value
        if (!current.sourceAvailable) return
        val clamped = positionMs.coerceIn(0L, current.durationMs.coerceAtLeast(positionMs.coerceAtLeast(0L)))
        engine.seekTo(clamped)
        _state.value = current.copy(
            positionMs = clamped,
            activePosition = timeline.active(clamped),
        )
    }

    fun togglePlayPause() {
        val current = _state.value
        if (!current.sourceAvailable) return
        if (current.isPlaying) {
            engine.pause()
            _state.value = current.copy(isPlaying = false)
        } else {
            engine.play()
            _state.value = current.copy(isPlaying = true, errorMessage = null)
        }
    }

    fun pauseForExternalEvent() {
        if (_state.value.isPlaying) {
            engine.pause()
            _state.value = _state.value.copy(isPlaying = false)
        }
    }

    fun setSpeed(speed: Float) {
        val normalized = PlaybackUiState.SPEED_STEPS.minByOrNull { kotlin.math.abs(it - speed) } ?: 1.0f
        engine.setSpeed(normalized)
        _state.value = _state.value.copy(speed = normalized)
    }

    fun cycleSpeed() {
        val steps = PlaybackUiState.SPEED_STEPS
        val idx = steps.indexOfFirst { kotlin.math.abs(it - _state.value.speed) < 0.05f }
        val next = steps[(idx + 1) % steps.size]
        setSpeed(next)
    }

    /** Пользователь прокрутил список вручную — слежение паузится. */
    fun onManualScroll() {
        if (_state.value.isFollowing) {
            _state.value = _state.value.copy(isFollowing = false)
        }
    }

    /** Кнопка «К воспроизведению» — возвращаем слежение и прокрутку к активному месту. */
    fun returnToPlayback() {
        val current = _state.value
        _state.value = current.copy(
            isFollowing = true,
            followScrollNonce = current.followScrollNonce + 1,
        )
    }

    fun release() {
        engine.release()
    }
}

/**
 * Реализация [PlaybackEngine] на Media3 ExoPlayer с выбором точной аудиодорожки,
 * управлением аудиофокусом и резервной подготовкой локального WAV через
 * [AudioImport.preparePlayableWav], если контейнер/дорожка несовместимы с Media3.
 */
internal class Media3PlaybackEngine(
    private val context: Context,
    private val fallbackWavProvider: (Uri, Int, String) -> File = { uri, track, id ->
        AudioImport(context).preparePlayableWav(uri, track, id)
    },
) : PlaybackEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var player: ExoPlayer? = null
    private var listener: PlaybackEngine.Listener? = null
    private var currentUri: Uri? = null
    private var currentTrackIndex: Int = 1
    private var currentRecordId: String = ""
    private var usingFallbackWav: Boolean = false
    private var trackVerified: Boolean = false
    private var pendingSeekMs: Long? = null
    private var pendingAutoPlay: Boolean = false
    private var focusRequest: AudioFocusRequest? = null

    private val pollRunnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            listener?.onPosition(p.currentPosition.coerceAtLeast(0L))
            if (p.isPlaying) {
                mainHandler.postDelayed(this, POSITION_POLL_MS)
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            -> pause()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            listener?.onPlayingChanged(isPlaying)
            mainHandler.removeCallbacks(pollRunnable)
            if (isPlaying) {
                mainHandler.post(pollRunnable)
            } else {
                player?.let { listener?.onPosition(it.currentPosition.coerceAtLeast(0L)) }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = player ?: return
            if (playbackState == Player.STATE_READY) {
                val dur = p.duration
                if (dur != C.TIME_UNSET && dur > 0L) listener?.onDuration(dur)
                pendingSeekMs?.let { seek ->
                    pendingSeekMs = null
                    p.seekTo(seek)
                }
                if (pendingAutoPlay && trackVerified) {
                    pendingAutoPlay = false
                    if (requestAudioFocus()) p.play()
                }
            } else if (playbackState == Player.STATE_ENDED) {
                listener?.onPlayingChanged(false)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (usingFallbackWav) {
                trackVerified = true
                return
            }
            applyRequestedAudioTrack(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!usingFallbackWav) {
                tryFallbackWav("Контейнер не поддерживается напрямую: ${error.errorCodeName}")
            } else {
                listener?.onError(error.localizedMessage ?: error.errorCodeName)
            }
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        return ExoPlayer.Builder(context).build().also { built ->
            built.addListener(playerListener)
            player = built
        }
    }

    override fun setListener(listener: PlaybackEngine.Listener?) {
        this.listener = listener
    }

    override fun open(uri: Uri, audioTrackIndex: Int, recordId: String) {
        stopAndDetach()
        currentUri = uri
        currentTrackIndex = audioTrackIndex.coerceAtLeast(1)
        currentRecordId = recordId
        usingFallbackWav = false
        trackVerified = currentTrackIndex == 1
        val p = ensurePlayer()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
        p.setMediaItem(MediaItem.fromUri(uri))
        p.prepare()
    }

    private fun applyRequestedAudioTrack(tracks: Tracks) {
        val p = player ?: return
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return
        val targetOrdinal = currentTrackIndex - 1
        if (targetOrdinal == 0 && audioGroups.size == 1) {
            trackVerified = true
            return
        }
        // Находим дорожку с точным 1-индексом среди аудиопотоков.
        var ordinal = 0
        for (group in audioGroups) {
            for (trackIdx in 0 until group.length) {
                if (ordinal == targetOrdinal) {
                    if (!group.isTrackSupported(trackIdx)) {
                        tryFallbackWav("Аудиодорожка #$currentTrackIndex не поддерживается Media3")
                        return
                    }
                    val override = TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIdx))
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .addOverride(override)
                        .build()
                    trackVerified = true
                    if (pendingAutoPlay && p.playbackState == Player.STATE_READY) {
                        pendingAutoPlay = false
                        if (requestAudioFocus()) p.play()
                    }
                    return
                }
                ordinal++
            }
        }
        // Никогда не воспроизводим чужую дорожку: если нужной нет, готовим её через декодер или сообщаем причину.
        p.pause()
        tryFallbackWav("Не удалось выбрать аудиодорожку #$currentTrackIndex в Media3")
    }

    private fun tryFallbackWav(failureReason: String) {
        val uri = currentUri ?: run {
            listener?.onError(failureReason)
            return
        }
        val track = currentTrackIndex
        val recId = currentRecordId
        usingFallbackWav = true
        Thread {
            val wavResult = runCatching { fallbackWavProvider(uri, track, recId) }
            mainHandler.post {
                if (currentRecordId != recId || currentUri != uri) return@post
                wavResult.onSuccess { wavFile ->
                    val p = ensurePlayer()
                    trackVerified = true
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .build()
                    p.setMediaItem(MediaItem.fromUri(Uri.fromFile(wavFile)))
                    p.prepare()
                }.onFailure { err ->
                    listener?.onError(err.message?.ifBlank { null } ?: failureReason)
                }
            }
        }.start()
    }

    override fun seekTo(positionMs: Long) {
        val p = player ?: return
        val safe = positionMs.coerceAtLeast(0L)
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_BUFFERING) {
            pendingSeekMs = safe
        }
        p.seekTo(safe)
        listener?.onPosition(safe)
    }

    override fun play() {
        val p = player ?: return
        if (!trackVerified) {
            pendingAutoPlay = true
            return
        }
        if (requestAudioFocus()) {
            p.play()
        }
    }

    override fun pause() {
        pendingAutoPlay = false
        player?.pause()
        abandonAudioFocus()
    }

    override fun stopAndDetach() {
        mainHandler.removeCallbacks(pollRunnable)
        pendingSeekMs = null
        pendingAutoPlay = false
        currentUri = null
        currentRecordId = ""
        usingFallbackWav = false
        trackVerified = false
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        abandonAudioFocus()
    }

    override fun setSpeed(speed: Float) {
        player?.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2.5f))
    }

    override fun release() {
        stopAndDetach()
        player?.removeListener(playerListener)
        player?.release()
        player = null
        listener = null
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        focusRequest = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        focusRequest?.let { am.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private companion object {
        const val POSITION_POLL_MS = 50L
    }
}
