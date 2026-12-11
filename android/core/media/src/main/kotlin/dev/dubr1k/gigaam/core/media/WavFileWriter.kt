package dev.dubr1k.gigaam.core.media

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Потоковая запись WAV: заголовок пишется сразу, размеры проставляются при
 * закрытии.
 *
 * Диктофон пишет звук по мере поступления, а не держит всю запись в памяти:
 * десять минут 16 кГц моно — это около 19 МБ, и на слабом телефоне такой
 * массив в куче лишний. Поэтому файл открыт на запись, а два поля размера
 * (`RIFF` и `data`) получают настоящие значения только в [close].
 */
class WavFileWriter(
    private val file: File,
    private val sampleRate: Int = 16_000,
    private val channels: Int = 1,
) : Closeable {

    private val output = RandomAccessFile(file, "rw")
    private var dataBytes = 0L
    private var closed = false

    init {
        output.setLength(0)
        output.write(header(dataBytes = 0))
    }

    /** Дописывает звук: значения PCM16 в диапазоне −32768…32767. */
    fun append(samples: ShortArray, count: Int = samples.size) {
        check(!closed) { "WAV уже закрыт" }
        if (count <= 0) return

        val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until count) bytes.putShort(samples[index])
        output.write(bytes.array())
        dataBytes += count * 2L
    }

    /** Сколько секунд уже записано. */
    fun seconds(): Double = if (sampleRate <= 0) 0.0 else dataBytes / 2.0 / channels / sampleRate

    override fun close() {
        if (closed) return
        closed = true
        try {
            output.seek(0)
            output.write(header(dataBytes))
        } finally {
            output.close()
        }
    }

    private fun header(dataBytes: Long): ByteArray {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36 + dataBytes).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }.array()
    }

    companion object {
        const val HEADER_SIZE = 44
    }
}
