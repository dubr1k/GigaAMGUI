package dev.dubr1k.gigaam.core.media

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Разбор WAV (RIFF/WAVE) в моно Float32.
 *
 * Нужен не как основной путь для пользовательских файлов — там работают
 * Media3 и MediaCodec, — а как проверяемый вход пайплайна и как формат, в
 * котором приходят тестовые записи и сохранённые результаты.
 *
 * Поддержаны PCM 8/16/24/32 бита, IEEE float 32/64, WAVE_FORMAT_EXTENSIBLE,
 * любое число каналов (сводятся в моно усреднением).
 */
class WavDecoder {

    fun decode(bytes: ByteArray): AudioClip {
        val header = parseHeader(bytes)
        val samples = readSamples(bytes, header)
        return AudioClip(samples, header.sampleRate)
    }

    /** Только собственные файлы [WavFileWriter] с фиксированным заголовком. */
    fun appendRecording(file: java.io.File, sink: PcmSpool) {
        RandomAccessFile(file, "r").use { input ->
            val bytes = ByteArray(WavFileWriter.HEADER_SIZE)
            if (input.length() < bytes.size) throw MediaFormatException("Файл короче заголовка WAV")
            input.readFully(bytes)
            val header = parseHeader(bytes)
            val declared = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(40).toLong() and 0xffffffffL
            var remaining = minOf(declared, input.length() - bytes.size) / header.blockAlign
            sink.reportDuration(remaining * 1_000_000L / header.sampleRate)
            val block = ByteArray(8192 * header.blockAlign)
            while (remaining > 0) {
                val frames = minOf(remaining, 8192L).toInt()
                val count = frames * header.blockAlign
                input.readFully(block, 0, count)
                val mono = readSamples(block, header.copy(dataOffset = 0, dataSize = count))
                sink.append(mono, 1, header.sampleRate)
                remaining -= frames
            }
        }
    }

    private data class Header(
        val audioFormat: Int,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataOffset: Int,
        val dataSize: Int,
    ) {
        val bytesPerSample: Int get() = bitsPerSample / 8
        val blockAlign: Int get() = channels * bytesPerSample
    }

    private fun parseHeader(bytes: ByteArray): Header {
        if (bytes.size < 44) throw MediaFormatException("Файл короче заголовка WAV")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != RIFF_TAG) throw MediaFormatException("Это не RIFF-файл")
        buffer.int // размер RIFF-блока не проверяем: встречается и нулевой
        if (buffer.int != WAVE_TAG) throw MediaFormatException("RIFF-файл без формата WAVE")

        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0

        while (buffer.remaining() >= 8) {
            val chunkId = buffer.int
            val chunkSize = buffer.int
            val chunkStart = buffer.position()
            val available = bytes.size - chunkStart
            val safeSize = if (chunkSize < 0) available else minOf(chunkSize, available)

            when (chunkId) {
                FMT_TAG -> {
                    if (safeSize < 16) throw MediaFormatException("Блок fmt короче 16 байт")
                    audioFormat = buffer.short.toInt() and 0xFFFF
                    channels = buffer.short.toInt() and 0xFFFF
                    sampleRate = buffer.int
                    buffer.int // byteRate
                    buffer.short // blockAlign
                    bitsPerSample = buffer.short.toInt() and 0xFFFF
                    if (audioFormat == EXTENSIBLE_FORMAT && safeSize >= 40) {
                        buffer.short // cbSize
                        buffer.short // validBitsPerSample
                        buffer.int // channelMask
                        // Первые два байта GUID и есть исходный код формата.
                        audioFormat = buffer.short.toInt() and 0xFFFF
                    }
                }

                DATA_TAG -> {
                    dataOffset = chunkStart
                    dataSize = safeSize
                }
            }

            // Каждый блок выравнивается по чётной границе.
            buffer.position(minOf(chunkStart + safeSize + (safeSize and 1), bytes.size))
        }

        if (channels <= 0) throw MediaFormatException("В файле нет блока fmt")
        if (dataOffset < 0) throw MediaFormatException("В файле нет блока data")
        if (channels > MAX_CHANNELS) {
            throw MediaFormatException("Слишком много каналов: $channels (предел $MAX_CHANNELS)")
        }
        if (sampleRate <= 0) throw MediaFormatException("Некорректная частота дискретизации: $sampleRate")
        if (bitsPerSample == 0) throw MediaFormatException("Не указана разрядность сэмпла")

        val supported = when (audioFormat) {
            FORMAT_PCM -> bitsPerSample in setOf(8, 16, 24, 32)
            FORMAT_FLOAT -> bitsPerSample in setOf(32, 64)
            else -> false
        }
        if (!supported) {
            throw MediaFormatException(
                "Неподдерживаемый формат WAV: код $audioFormat, разрядность $bitsPerSample",
            )
        }

        return Header(
            audioFormat = audioFormat,
            channels = channels,
            sampleRate = sampleRate,
            bitsPerSample = bitsPerSample,
            dataOffset = dataOffset,
            dataSize = dataSize,
        )
    }

    private fun readSamples(bytes: ByteArray, header: Header): FloatArray {
        val frameCount = header.dataSize / header.blockAlign
        if (frameCount <= 0) return FloatArray(0)

        val result = FloatArray(frameCount)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(header.dataOffset)

        for (frame in 0 until frameCount) {
            var sum = 0f
            for (channel in 0 until header.channels) {
                sum += readValue(buffer, header)
            }
            result[frame] = sum / header.channels
        }
        return result
    }

    private fun readValue(buffer: ByteBuffer, header: Header): Float = when (header.audioFormat) {
        FORMAT_PCM -> when (header.bitsPerSample) {
            8 -> ((buffer.get().toInt() and 0xFF) - 128) / 128f
            16 -> buffer.short / 32768f
            24 -> {
                val b0 = buffer.get().toInt() and 0xFF
                val b1 = buffer.get().toInt() and 0xFF
                val b2 = buffer.get().toInt()
                val value = (b2 shl 16) or (b1 shl 8) or b0
                value / 8388608f
            }

            32 -> buffer.int / 2147483648f
            else -> throw MediaFormatException("PCM ${header.bitsPerSample} бит не поддержан")
        }

        FORMAT_FLOAT -> when (header.bitsPerSample) {
            32 -> buffer.float
            64 -> buffer.double.toFloat()
            else -> throw MediaFormatException("Float ${header.bitsPerSample} бит не поддержан")
        }

        else -> throw MediaFormatException("Формат ${header.audioFormat} не поддержан")
    }

    private companion object {
        const val RIFF_TAG = 0x46464952 // "RIFF"
        const val WAVE_TAG = 0x45564157 // "WAVE"
        const val FMT_TAG = 0x20746D66 // "fmt "
        const val DATA_TAG = 0x61746164 // "data"
        const val FORMAT_PCM = 1
        const val FORMAT_FLOAT = 3
        const val EXTENSIBLE_FORMAT = 0xFFFE
        const val MAX_CHANNELS = 8
    }
}
