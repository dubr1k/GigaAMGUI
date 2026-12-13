package dev.dubr1k.gigaam.audio

import android.content.Context
import android.net.Uri
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSpool
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.models.AsrModelPreferences
import dev.dubr1k.gigaam.text.LocalizedError
import java.io.IOException
import java.util.concurrent.CancellationException

/** -1: Android с резервным декодером; 0: лучшая дорожка FFmpeg; 1…: номер среди аудиодорожек. */
internal fun importAudio(
    mode: Int,
    platform: () -> AudioClip,
    native: (Int) -> AudioClip,
): AudioClip {
    if (mode >= 0) return native(mode)
    try {
        val audio = platform()
        if (audio.samples.isNotEmpty()) return audio
    } catch (error: LocalizedError) {
        if (error.messageRes == R.string.error_audio_too_long || error.messageRes == R.string.error_open_file ||
            error.cause is CancellationException || error.cause is SecurityException) throw error
    }
    return native(0)
}

internal class AudioImport(private val context: Context) {
    private val platform = PlatformAudioDecoder(context)
    private val settings = AsrModelPreferences(context)

    fun decode(uri: Uri): AudioClip = importAudio(settings.audioMode, { platform.decode(uri) }) { track ->
        if (!FfAudio.available) throw LocalizedError(R.string.ff_unavailable)
        try {
            val maxSamples = minOf(Int.MAX_VALUE.toLong(), Runtime.getRuntime().maxMemory() / 8)
            PcmSpool.decode(context.cacheDir, Resampler(), Resampler.TARGET_RATE, maxSamples) { sink ->
                // Не переиспользуем дескриптор, который уже читал MediaExtractor.
                val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw LocalizedError(R.string.error_open_file)
                descriptor.use {
                    when (FfAudio.decode(it.fd, track, sink)) {
                        0 -> Unit
                        FfAudio.NO_TRACK -> throw LocalizedError(
                            if (track > 0) R.string.ff_missing_track else R.string.error_no_audio_track,
                        )
                        else -> throw LocalizedError(R.string.ff_failed)
                    }
                }
            }
        } catch (_: PcmSpool.TooLong) {
            throw LocalizedError(R.string.error_audio_too_long)
        } catch (_: OutOfMemoryError) {
            throw LocalizedError(R.string.error_audio_too_long)
        } catch (_: UnsatisfiedLinkError) {
            throw LocalizedError(R.string.ff_unavailable)
        } catch (error: IOException) {
            throw LocalizedError(R.string.error_read_file, listOf(error.message.orEmpty()), error)
        }
    }
}
