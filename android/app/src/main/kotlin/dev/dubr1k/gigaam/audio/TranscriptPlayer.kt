package dev.dubr1k.gigaam.audio

import android.net.Uri
import android.view.TextureView
import dev.dubr1k.gigaam.core.asr.ActivePosition
import dev.dubr1k.gigaam.core.asr.PlaybackTarget
import dev.dubr1k.gigaam.core.asr.PlaybackTimeline
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.diarization.ReadingBlock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
        fun onVideoTrack(aspect: Float?, unsupported: Boolean)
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
    fun play(endMs: Long? = null)
    fun setVideoOutput(view: TextureView?)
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
    val videoAspect: Float? = null,
    val showVideo: Boolean = false,
    val videoUnsupported: Boolean = false,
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
    private var preferVideo: Boolean = true,
    private val saveVideoPreference: (Boolean) -> Unit = {},
) {
    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private var timeline: PlaybackTimeline = PlaybackTimeline(emptyList())
    private var sourceUri: Uri? = null
    private var output: TextureView? = null
    private var selectionEnd: Long? = null

    init {
        engine.setListener(object : PlaybackEngine.Listener {
            override fun onPosition(positionMs: Long) {
                val end = selectionEnd
                if (end != null && positionMs >= end) {
                    selectionEnd = null
                    engine.pause()
                    engine.seekTo(end)
                    _state.value = _state.value.copy(isPlaying = false, positionMs = end, activePosition = timeline.active(end - 1))
                    return
                }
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

            override fun onVideoTrack(aspect: Float?, unsupported: Boolean) {
                val current = _state.value
                if (!current.sourceAvailable) return
                _state.value = current.copy(
                    videoAspect = aspect,
                    showVideo = aspect != null && preferVideo,
                    videoUnsupported = unsupported,
                )
            }

            override fun onError(reason: String) {
                selectionEnd = null
                _state.value = _state.value.copy(
                    isPlaying = false,
                    sourceAvailable = false,
                    showVideo = false,
                    videoAspect = null,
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
        detach()
        timeline = PlaybackTimeline.fromTranscript(transcript)
        val entry = resolvedSource.entry
        val uri = when (resolvedSource) {
            is ResolvedPlaybackSource.LocalFile -> Uri.fromFile(resolvedSource.file)
            is ResolvedPlaybackSource.ContentDocument -> resolvedSource.uri
            is ResolvedPlaybackSource.Unavailable -> null
        }
        sourceUri = uri
        val track = entry.audioTrackIndex.coerceAtLeast(1)
        _state.value = PlaybackUiState(
            recordId = recordId,
            sourceAvailable = uri != null,
            unavailableReason = (resolvedSource as? ResolvedPlaybackSource.Unavailable)?.reason,
            audioTrackIndex = track,
            durationMs = maxOf(0L, (transcript.durationSeconds * 1000).toLong(), entry.durationMs),
            speed = _state.value.speed,
            hasWordTimestamps = timeline.hasWordTimestamps,
        )
        if (uri != null) {
            engine.open(uri, track, recordId)
            engine.setSpeed(_state.value.speed)
        }
    }

    fun detach() {
        selectionEnd = null
        sourceUri = null
        output = null
        engine.stopAndDetach()
        timeline = PlaybackTimeline(emptyList())
        _state.value = PlaybackUiState(speed = _state.value.speed)
    }

    internal fun showVideo(enabled: Boolean) {
        val current = _state.value
        if (current.videoAspect == null || current.showVideo == enabled) return
        preferVideo = enabled
        saveVideoPreference(enabled)
        _state.value = current.copy(showVideo = enabled)
    }

    internal fun bindVideo(view: TextureView) {
        if (!_state.value.showVideo || output === view) return
        output = view
        engine.setVideoOutput(view)
    }

    internal fun unbindVideo(view: TextureView) {
        if (output !== view) return
        output = null
        engine.setVideoOutput(null)
    }

    internal fun videoClip(range: TranscriptRange): VideoClip? {
        val state = _state.value
        if (state.videoAspect == null) return null
        return VideoClip(sourceUri ?: return null, state.audioTrackIndex, range.bounded(state.durationMs) ?: return null)
    }

    fun seekAndPlay(target: PlaybackTarget) = startAt(target.startMs, null)

    internal fun playSelection(range: TranscriptRange) {
        val bounded = range.bounded(_state.value.durationMs) ?: return
        startAt(bounded.startMs, bounded.endMs)
    }

    private fun startAt(timeMs: Long, endMs: Long?) {
        val current = _state.value
        if (!current.sourceAvailable) return
        val startMs = timeMs.coerceAtLeast(0L)
        selectionEnd = endMs
        _state.value = current.copy(
            positionMs = startMs,
            activePosition = timeline.active(startMs),
            isPlaying = true,
            isFollowing = endMs == null || current.isFollowing,
            errorMessage = null,
        )
        engine.seekTo(startMs)
        engine.play(endMs)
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
        selectionEnd = null
        val clamped = positionMs.coerceIn(0L, current.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
        _state.value = current.copy(
            positionMs = clamped,
            activePosition = timeline.active(clamped),
            isFollowing = true,
        )
        engine.seekTo(clamped)
    }

    fun togglePlayPause() {
        val current = _state.value
        if (!current.sourceAvailable) return
        if (current.isPlaying) {
            pauseForExternalEvent()
        } else {
            if (current.durationMs > 0 && current.positionMs >= current.durationMs) seekTo(0)
            _state.value = _state.value.copy(isPlaying = true, errorMessage = null)
            engine.play(selectionEnd)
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
        detach()
        engine.release()
    }
}
