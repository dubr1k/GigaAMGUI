package dev.dubr1k.gigaam.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.MediaFormatException
import dev.dubr1k.gigaam.core.media.Resampler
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

    fun decode(uri: Uri): AudioClip {
        val extractor = MediaExtractor()
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                extractor.setDataSource(descriptor.fileDescriptor)
            } ?: throw MediaFormatException("Не удалось открыть файл")

            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: throw MediaFormatException("В файле нет звуковой дорожки")

            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw MediaFormatException("Не удалось определить кодек")

            val pcm = decodeTrack(extractor, inputFormat, mime)
            val resampled = resampler.resample(pcm.samples, pcm.sampleRate, targetSampleRate)
            return resampled
        } catch (error: MediaFormatException) {
            throw error
        } catch (error: Exception) {
            throw MediaFormatException("Не удалось прочитать файл: ${error.message}", error)
        } finally {
            extractor.release()
        }
    }

    private data class Pcm(val samples: FloatArray, val sampleRate: Int)

    private fun decodeTrack(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
    ): Pcm {
        val codec = MediaCodec.createDecoderByType(mime)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val declaredRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            android.media.AudioFormat.ENCODING_PCM_16BIT
        }

        val output = ChunkedFloats()
        var outputRate = declaredRate

        try {
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex)
                            ?: throw MediaFormatException("Кодек не выдал входной буфер")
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
                        if (changed.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outputRate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                    }

                    else -> {
                        if (outputIndex >= 0) {
                            val buffer = codec.getOutputBuffer(outputIndex)
                            if (buffer != null && info.size > 0) {
                                appendPcm(buffer, info, channels, pcmEncoding, output)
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

        return Pcm(output.toFloatArray(), outputRate)
    }

    private fun appendPcm(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        pcmEncoding: Int,
        output: ChunkedFloats,
    ) {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        val slice = buffer.slice().order(ByteOrder.nativeOrder())

        when (pcmEncoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                val values = FloatArray(slice.remaining() / 4)
                slice.asFloatBuffer().get(values)
                output.addMixed(values, channels)
            }

            android.media.AudioFormat.ENCODING_PCM_8BIT -> {
                val values = FloatArray(slice.remaining())
                for (index in values.indices) {
                    values[index] = ((slice.get().toInt() and 0xFF) - 128) / 128f
                }
                output.addMixed(values, channels)
            }

            else -> {
                val shorts = ShortArray(slice.remaining() / 2)
                slice.asShortBuffer().get(shorts)
                val values = FloatArray(shorts.size) { shorts[it] / 32768f }
                output.addMixed(values, channels)
            }
        }
    }

    /** Набор сэмплов, который растёт без повторного копирования всего массива. */
    private class ChunkedFloats {
        private val chunks = ArrayList<FloatArray>()
        private var size = 0

        fun addMixed(values: FloatArray, channels: Int) {
            if (channels <= 1) {
                chunks.add(values)
                size += values.size
                return
            }
            val frames = values.size / channels
            val mixed = FloatArray(frames)
            for (frame in 0 until frames) {
                var sum = 0f
                for (channel in 0 until channels) {
                    sum += values[frame * channels + channel]
                }
                mixed[frame] = sum / channels
            }
            chunks.add(mixed)
            size += mixed.size
        }

        fun toFloatArray(): FloatArray {
            val result = FloatArray(size)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(result, offset)
                offset += chunk.size
            }
            return result
        }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
    }
}
