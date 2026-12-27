package dev.dubr1k.gigaam.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dubr1k.gigaam.audio.PlaybackSourceEntry
import dev.dubr1k.gigaam.audio.PlaybackUiState
import dev.dubr1k.gigaam.audio.ResolvedPlaybackSource
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.UnavailableReason
import dev.dubr1k.gigaam.core.asr.Transcript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Жизненный цикл источника принадлежит видимому результату или редактору, а не всему Activity. */
class TranscriptPlaybackSession(
    val controller: TranscriptPlayerController,
    val recordId: String,
    private val resolve: (String) -> ResolvedPlaybackSource,
    private val relink: Int = 0,
) {
    @Composable
    internal fun state(transcript: Transcript): PlaybackUiState? {
        val state by controller.state.collectAsStateWithLifecycle()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(controller, recordId, transcript, relink) {
            val source = withContext(Dispatchers.IO) {
                try {
                    resolve(recordId)
                } catch (_: IOException) {
                    ResolvedPlaybackSource.Unavailable(PlaybackSourceEntry(recordId), UnavailableReason.FILE_MISSING)
                } catch (_: SecurityException) {
                    ResolvedPlaybackSource.Unavailable(PlaybackSourceEntry(recordId), UnavailableReason.PERMISSION_REVOKED)
                }
            }
            controller.attach(recordId, transcript, source)
        }
        DisposableEffect(controller, recordId, transcript, relink) {
            onDispose { controller.detach() }
        }
        DisposableEffect(controller, lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                // В PiP Activity приостановлен (ON_PAUSE), но всё ещё видим.
                if (event == Lifecycle.Event.ON_STOP) controller.pauseForExternalEvent()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        return state.takeIf { it.recordId == recordId }
    }
}
