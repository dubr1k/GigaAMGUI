package dev.dubr1k.gigaam.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Диктофон пишет файл по ходу записи, поэтому проверяем именно то, что потом
 * читает декодер: настоящий заголовок, верные размеры и сам звук.
 */
class WavFileWriterTest {

    private fun tempFile(): File = Files.createTempFile("rec", ".wav").toFile().also { it.deleteOnExit() }

    @Test
    fun writtenFileIsReadableByTheDecoder() {
        val file = tempFile()
        val samples = ShortArray(16_000) { index -> (index % 1000).toShort() }

        WavFileWriter(file, sampleRate = 16_000).use { writer ->
            writer.append(samples)
        }

        val clip = WavDecoder().decode(file.readBytes())

        assertEquals(16_000, clip.sampleRate)
        assertEquals(samples.size, clip.samples.size)
        // Значение 100 из PCM16 — это 100/32768 после нормализации.
        assertEquals(100f / 32_768f, clip.samples[100], 1e-6f)
        // Последний образец: 15999 % 1000 = 999.
        assertEquals(999f / 32_768f, clip.samples.last(), 1e-6f)
    }

    @Test
    fun headerSizesMatchDataLength() {
        val file = tempFile()
        val samples = ShortArray(1000)

        WavFileWriter(file, sampleRate = 16_000).use { writer -> writer.append(samples) }

        val bytes = file.readBytes()
        assertEquals(WavFileWriter.HEADER_SIZE + samples.size * 2, bytes.size)

        fun int(offset: Int): Int = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals("длина RIFF", bytes.size - 8, int(4))
        assertEquals("длина data", samples.size * 2, int(40))
    }

    @Test
    fun appendingInChunksGivesTheSameResultAsOneBlock() {
        val chunked = tempFile()
        val single = tempFile()
        val samples = ShortArray(4_000) { index -> (index % 300).toShort() }

        WavFileWriter(chunked).use { writer ->
            var offset = 0
            while (offset < samples.size) {
                val count = minOf(700, samples.size - offset)
                writer.append(samples.copyOfRange(offset, offset + count))
                offset += count
            }
        }
        WavFileWriter(single).use { writer -> writer.append(samples) }

        val fromChunks = WavDecoder().decode(chunked.readBytes())
        val oneBlock = WavDecoder().decode(single.readBytes())

        assertTrue("образцы должны совпасть", fromChunks.samples.contentEquals(oneBlock.samples))
    }

    @Test
    fun secondsFollowWrittenAmount() {
        val file = tempFile()
        WavFileWriter(file, sampleRate = 16_000).use { writer ->
            assertEquals(0.0, writer.seconds(), 1e-9)
            writer.append(ShortArray(8_000))
            assertEquals(0.5, writer.seconds(), 1e-9)
            writer.append(ShortArray(8_000))
            assertEquals(1.0, writer.seconds(), 1e-9)
        }
    }

    @Test
    fun closeIsIdempotent() {
        val file = tempFile()
        val writer = WavFileWriter(file)
        writer.append(ShortArray(10))
        writer.close()
        writer.close()

        assertEquals(WavFileWriter.HEADER_SIZE + 20, file.readBytes().size)
    }
}
