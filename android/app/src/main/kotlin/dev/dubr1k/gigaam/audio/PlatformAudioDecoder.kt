package dev.dubr1k.gigaam.audio

import dev.dubr1k.gigaam.core.media.DecodeProgress
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.media.Resampler
import dev.dubr1k.gigaam.core.media.PcmSpool
import dev.dubr1k.gigaam.text.LocalizedError
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Достаёт аудиодорожку из любого файла, который умеет платформа
 * (`mp4`, `mkv`, `webm`, `mov`, `m4a`, `aac`, `mp3`, `wav`, `ogg`, `flac`,
 * `3gp`), декодирует её через MediaCodec и приводит к 16 кГц моно.
 *
 * Работает на платформенных классах, без Media3: тот же MediaExtractor и
 * MediaCodec, на которые опирается ExoPlayer, но без лишних зависимостей.
 * Видеодорожка просто игнорируется — для расшифровки нужен только звук.
 *
 * Код Android-зависимый: на хосте не выполняется, проверяется сборкой и на
 * устройстве.
 */
class PlatformAudioDecoder(
    private val context: Context,
    private val targetSampleRate: Int = Resampler.TARGET_RATE,
    private val resampler: Resampler = Resampler(),
) {

    /** Декодирует первую аудиодорожку контейнера и возвращает её 1-индекс среди аудиодорожек. */
    fun decodeWithTrack(uri: Uri, onProgress: DecodeProgress? = null): DecodedAudio {
        val extractor = MediaExtractor()
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                extractor.setDataSource(descriptor.fileDescriptor)
            } ?: throw LocalizedError(R.string.error_open_file)

            var audioOrdinal = 0
            var selectedTrack = -1
            for (index in 0 until extractor.trackCount) {
                if (extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioOrdinal++
                    if (selectedTrack < 0) {
                        selectedTrack = index
                        break
                    }
                }
            }
            if (selectedTrack < 0) throw LocalizedError(R.string.error_no_audio_track)

            extractor.selectTrack(selectedTrack)
            val inputFormat = extractor.getTrackFormat(selectedTrack)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw LocalizedError(R.string.error_codec)

            val clip = PcmSpool.decode(context.cacheDir, resampler, targetSampleRate, onProgress = onProgress) { output ->
                if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    output.reportDuration(inputFormat.getLong(MediaFormat.KEY_DURATION))
                }
                decodeTrack(extractor, inputFormat, mime, output)
            }
            return DecodedAudio(clip = clip, audioTrackIndex = audioOrdinal, decoderKind = DECODER_PLATFORM)
        } catch (_: PcmSpool.TooLong) {
            throw LocalizedError(R.string.error_audio_too_long)
        } catch (_: OutOfMemoryError) {
            throw LocalizedError(R.string.error_audio_too_long)
        } catch (error: InterruptedException) {
            throw error
        } catch (error: LocalizedError) {
            throw error
        } catch (error: Exception) {
            throw LocalizedError(R.string.error_read_file, listOf(error.message ?: ""), error)
        } finally {
            extractor.release()
        }
    }

    companion object {
        const val DECODER_PLATFORM = "platform"
        private const val TIMEOUT_US = 10_000L
    }

    private fun decodeTrack(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        output: PcmSpool,
    ) {
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val declaredRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            android.media.AudioFormat.ENCODING_PCM_16BIT
        }

        val codec = MediaCodec.createDecoderByType(mime)
        var outputRate = declaredRate

        try {
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            var lastProgress = android.os.SystemClock.elapsedRealtime()
            while (!outputDone) {
                if (Thread.interrupted()) throw InterruptedException()
                if (android.os.SystemClock.elapsedRealtime() - lastProgress > 15_000L) {
                    throw LocalizedError(R.string.error_codec)
                }
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        lastProgress = android.os.SystemClock.elapsedRealtime()
                        val buffer = codec.getInputBuffer(inputIndex)
                            ?: throw LocalizedError(R.string.error_codec_buffer)
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val changed = codec.outputFormat
                        if (changed.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (changed.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = changed.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        if (changed.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outputRate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                    }

                    else -> {
                        if (outputIndex >= 0) {
                            lastProgress = android.os.SystemClock.elapsedRealtime()
                            val buffer = codec.getOutputBuffer(outputIndex)
                            if (buffer != null && info.size > 0) {
                                appendPcm(buffer, info, channels, pcmEncoding, outputRate, output)
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun appendPcm(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        pcmEncoding: Int,
        rate: Int,
        output: PcmSpool,
    ) {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        val slice = buffer.slice().order(ByteOrder.nativeOrder())

        when (pcmEncoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                val values = FloatArray(slice.remaining() / 4)
                slice.asFloatBuffer().get(values)
                output.append(values, channels, rate)
            }

            android.media.AudioFormat.ENCODING_PCM_8BIT -> {
                val values = FloatArray(slice.remaining())
                for (index in values.indices) {
                    values[index] = ((slice.get().toInt() and 0xFF) - 128) / 128f
                }
                output.append(values, channels, rate)
            }

            else -> {
                val shorts = ShortArray(slice.remaining() / 2)
                slice.asShortBuffer().get(shorts)
                val values = FloatArray(shorts.size) { shorts[it] / 32768f }
                output.append(values, channels, rate)
            }
        }
    }
}
