package dev.dubr1k.gigaam.core.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Записывает целевое моно на диск; VAD, ASR и диаризация читают свои окна независимо. */
class PcmSpool private constructor(
    private val file: RandomAccessFile,
    private val resampler: Resampler,
    private val targetRate: Int,
    private val maxSamples: Long,
) {
    private val buffer = ByteBuffer.allocate(64 * 1024).order(ByteOrder.nativeOrder())
    private var stream: Resampler.Stream? = null
    private var rate = 0
    private var size = 0L

    class TooLong : Exception()

    fun append(values: FloatArray, channels: Int, sampleRate: Int) {
        if (Thread.interrupted()) throw InterruptedException()
        require(channels > 0 && values.size % channels == 0)
        if (values.isEmpty()) return
        if (rate != sampleRate) {
            stream?.finish()
            stream = resampler.Stream(sampleRate, targetRate) { value ->
                if (size >= maxSamples) throw TooLong()
                if (!buffer.hasRemaining()) flush()
                buffer.putFloat(value)
                size++
            }
            rate = sampleRate
        }
        val mono = if (channels == 1) values else FloatArray(values.size / channels) { frame ->
            var sum = 0f
            for (channel in 0 until channels) sum += values[frame * channels + channel]
            sum / channels
        }
        checkNotNull(stream).append(mono)
    }

    private fun flush() {
        file.write(buffer.array(), 0, buffer.position())
        buffer.clear()
    }

    private fun finish(): PcmSource {
        stream?.finish()
        flush()
        return DiskPcm(file, targetRate, size.toInt(), buffer)
    }

    private class DiskPcm(
        private val file: RandomAccessFile,
        override val sampleRate: Int,
        override val sampleCount: Int,
        private val buffer: ByteBuffer,
    ) : PcmSource {
        override fun read(from: Int, to: Int): FloatArray {
            require(from in 0..to && to <= sampleCount)
            if (Thread.interrupted()) throw InterruptedException()
            file.seek(from * 4L)
            val samples = FloatArray(to - from)
            var offset = 0
            while (offset < samples.size) {
                if (Thread.interrupted()) throw InterruptedException()
                val count = minOf(buffer.capacity() / 4, samples.size - offset)
                file.readFully(buffer.array(), 0, count * 4)
                buffer.asFloatBuffer().get(samples, offset, count)
                offset += count
            }
            return samples
        }

        override fun close() = file.close()
    }

    companion object {
        /** Дескриптор переходит к вызывающему только после успешного сброса хвоста. */
        fun decode(
            directory: File,
            resampler: Resampler,
            targetRate: Int,
            maxSamples: Long = Int.MAX_VALUE.toLong(),
            feed: (PcmSpool) -> Unit,
        ): PcmSource {
            require(maxSamples in 1..Int.MAX_VALUE.toLong())
            val tmp = File.createTempFile("pcm-", ".raw", directory)
            val file = try {
                RandomAccessFile(tmp, "rw")
            } catch (error: Throwable) {
                tmp.delete()
                throw error
            }
            try {
                // Android/Linux: после unlink даже аварийный выход не оставит запись на диске.
                check(tmp.delete())
                val spool = PcmSpool(file, resampler, targetRate, maxSamples)
                feed(spool)
                return spool.finish()
            } catch (error: Throwable) {
                file.close()
                throw error
            }
        }
    }
}
