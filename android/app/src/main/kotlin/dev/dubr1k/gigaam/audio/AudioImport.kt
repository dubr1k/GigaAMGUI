package dev.dubr1k.gigaam.audio

import dev.dubr1k.gigaam.core.media.DecodeProgress
import android.content.Context
import android.net.Uri
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.media.PcmSource
import dev.dubr1k.gigaam.core.media.PcmSpool
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.models.AsrModelPreferences
import dev.dubr1k.gigaam.text.LocalizedError
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/** Результат декодирования с фактическим 1-индексом выбранной аудиодорожки. */
data class DecodedAudio(
    val clip: PcmSource,
    /** Фактический 1-индекс аудиопотока в контейнере (даже при автовыборе FFmpeg). */
    val audioTrackIndex: Int = 1,
    val decoderKind: String = PlatformAudioDecoder.DECODER_PLATFORM,
)

/** -1: Android с резервным декодером; 0: лучшая дорожка FFmpeg; 1…: номер среди аудиодорожек. */
internal fun importAudio(
    mode: Int,
    platform: () -> PcmSource,
    native: (Int) -> PcmSource,
): PcmSource = importAudioWithTrack(
    mode = mode,
    platform = { DecodedAudio(platform(), audioTrackIndex = 1, decoderKind = PlatformAudioDecoder.DECODER_PLATFORM) },
    native = { track -> DecodedAudio(native(track), audioTrackIndex = if (track > 0) track else 1, decoderKind = DECODER_FFMPEG) },
).clip

internal fun importAudioWithTrack(
    mode: Int,
    platform: () -> DecodedAudio,
    native: (Int) -> DecodedAudio,
): DecodedAudio {
    if (mode >= 0) return native(mode)
    try {
        val audio = platform()
        if (audio.clip.sampleCount > 0) return audio
        audio.clip.close()
    } catch (error: LocalizedError) {
        if (error.messageRes == R.string.error_audio_too_long || error.messageRes == R.string.error_open_file ||
            error.cause is CancellationException || error.cause is SecurityException
        ) throw error
    }
    return native(0)
}

internal const val DECODER_FFMPEG = "ffmpeg"

internal class AudioImport(private val context: Context) {
    private val platform = PlatformAudioDecoder(context)
    private val settings = AsrModelPreferences(context)

    fun decodeWithTrack(uri: Uri, forcedTrack: Int? = null, onProgress: DecodeProgress? = null): DecodedAudio {
        val mode = forcedTrack ?: settings.audioMode
        return importAudioWithTrack(mode, { platform.decodeWithTrack(uri, onProgress) }) { track ->
            if (!FfAudio.available) throw LocalizedError(R.string.ff_unavailable)
            var chosenTrack = if (track > 0) track else 1
            try {
                val clip = PcmSpool.decode(context.cacheDir, Resampler(), Resampler.TARGET_RATE, onProgress = onProgress) { sink ->
                    // Не переиспользуем дескриптор, который уже читал MediaExtractor.
                    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                        ?: throw LocalizedError(R.string.error_open_file)
                    descriptor.use {
                        val (status, actualTrack) = FfAudio.decodeReportingTrack(it.fd, track, sink)
                        chosenTrack = actualTrack
                        when (status) {
                            0 -> Unit
                            FfAudio.NO_TRACK -> throw LocalizedError(
                                if (track > 0) R.string.ff_missing_track else R.string.error_no_audio_track,
                            )
                            else -> throw LocalizedError(R.string.ff_failed)
                        }
                    }
                }
                DecodedAudio(clip = clip, audioTrackIndex = chosenTrack, decoderKind = DECODER_FFMPEG)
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

    /**
     * Подготовить локальный WAV той же дорожки через тот же декодер, если
     * контейнер или дорожка несовместимы с Media3. Кэш ограничен по сроку и объёму.
     */
    fun preparePlayableWav(
        uri: Uri,
        audioTrackIndex: Int,
        cacheKey: String,
        cacheDir: File = File(context.cacheDir, PLAYBACK_CACHE_DIR),
    ): File {
        cleanupPlaybackCache(cacheDir)
        cacheDir.mkdirs()
        val safeKey = cacheKey.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "track" }
        val target = File(cacheDir, "${safeKey}_t$audioTrackIndex.wav")
        if (target.isFile && target.length() > WAV_HEADER_BYTES) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val tmp = File(cacheDir, "${target.name}.tmp")
        try {
            decodeWithTrack(uri, forcedTrack = audioTrackIndex.coerceAtLeast(1)).clip.use { clip ->
                if (clip.sampleCount * 2L + WAV_HEADER_BYTES > MAX_PLAYBACK_CACHE_BYTES) {
                    throw LocalizedError(R.string.error_audio_too_long)
                }
                writePcm16MonoWav(tmp, clip)
            }
            if (!tmp.renameTo(target)) throw IOException("Не удалось сохранить временный WAV для плеера")
        } finally {
            tmp.delete()
        }
        cleanupPlaybackCache(cacheDir)
        return target
    }

    companion object {
        const val PLAYBACK_CACHE_DIR = "playback_wav"
        const val MAX_PLAYBACK_CACHE_BYTES = 64L * 1024L * 1024L
        const val MAX_PLAYBACK_CACHE_AGE_MS = 24L * 60L * 60L * 1000L
        private const val WAV_HEADER_BYTES = 44

        fun cleanupPlaybackCache(
            cacheDir: File,
            nowMs: Long = System.currentTimeMillis(),
            maxBytes: Long = MAX_PLAYBACK_CACHE_BYTES,
            maxAgeMs: Long = MAX_PLAYBACK_CACHE_AGE_MS,
        ) {
            if (!cacheDir.isDirectory) return
            val files = cacheDir.listFiles { f -> f.isFile }?.toMutableList() ?: return
            val iter = files.iterator()
            while (iter.hasNext()) {
                val f = iter.next()
                if (f.name.endsWith(".tmp") || nowMs - f.lastModified() > maxAgeMs) {
                    f.delete()
                    iter.remove()
                }
            }
            files.sortBy { it.lastModified() }
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= maxBytes) break
                total -= f.length()
                f.delete()
            }
        }

        private fun writePcm16MonoWav(file: File, clip: PcmSource) {
            val sampleRate = clip.sampleRate
            val dataBytes = clip.sampleCount * 2
            val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataBytes)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1) // PCM
            header.putShort(1) // mono
            header.putInt(sampleRate)
            header.putInt(sampleRate * 2)
            header.putShort(2)
            header.putShort(16)
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataBytes)

            FileOutputStream(file).use { out ->
                out.write(header.array())
                val chunk = ByteArray(8192)
                var pos = 0
                while (pos < clip.sampleCount) {
                    val count = minOf(chunk.size / 2, clip.sampleCount - pos)
                    val samples = clip.read(pos, pos + count)
                    for (i in 0 until count) {
                        val s = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        chunk[i * 2] = (s.toInt() and 0xFF).toByte()
                        chunk[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
                    }
                    out.write(chunk, 0, count * 2)
                    pos += count
                }
            }
        }
    }
}
