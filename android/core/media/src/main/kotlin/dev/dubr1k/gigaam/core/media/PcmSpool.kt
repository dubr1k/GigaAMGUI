package dev.dubr1k.gigaam.core.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Сохраняет только целевое моно. Полный FloatArray нужен один раз, на входе ASR. */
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

    private fun finish(): AudioClip {
        stream?.finish()
        flush()
        file.seek(0)
        val samples = FloatArray(size.toInt())
        var offset = 0
        while (offset < samples.size) {
            if (Thread.interrupted()) throw InterruptedException()
            val count = minOf(buffer.capacity() / 4, samples.size - offset)
            file.readFully(buffer.array(), 0, count * 4)
            buffer.asFloatBuffer().get(samples, offset, count)
            offset += count
        }
        return AudioClip(samples, targetRate)
    }

    companion object {
        fun decode(
            directory: File,
            resampler: Resampler,
            targetRate: Int,
            maxSamples: Long,
            feed: (PcmSpool) -> Unit,
        ): AudioClip {
            require(maxSamples in 1..Int.MAX_VALUE.toLong())
            val tmp = File.createTempFile("pcm-", ".raw", directory)
            try {
                return RandomAccessFile(tmp, "rw").use { file ->
                    // Android/Linux: после unlink даже аварийный выход не оставит запись на диске.
                    check(tmp.delete())
                    val spool = PcmSpool(file, resampler, targetRate, maxSamples)
                    feed(spool)
                    spool.finish()
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }
}
