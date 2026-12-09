package dev.dubr1k.gigaam.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Разбор WAV сверяется с эталонами, записанными генератором
 * `tools/generate_media_reference.py` теми же байтами, что видит декодер.
 */
class WavDecoderTest {

    private val decoder = WavDecoder()

    @Test
    fun decodesMonoPcm16() {
        val clip = decoder.decode(resource("media/mono16k_pcm16.wav"))
        val expected = resourceFloats("media/mono16k_pcm16.f32")

        assertEquals(16_000, clip.sampleRate)
        assertEquals(expected.size, clip.samples.size)
        assertClose(expected, clip.samples, "моно PCM16")
        assertEquals(1.2, clip.durationSeconds, 1e-6)
    }

    @Test
    fun mixesStereoToMono() {
        val clip = decoder.decode(resource("media/stereo44k_pcm16.wav"))
        val expected = resourceFloats("media/stereo44k_mono.f32")

        assertEquals(44_100, clip.sampleRate)
        assertEquals(expected.size, clip.samples.size)
        assertClose(expected, clip.samples, "стерео → моно")
    }

    @Test
    fun decodesFloat32() {
        val clip = decoder.decode(resource("media/mono48k_float32.wav"))
        val expected = resourceFloats("media/mono48k_float32.f32")

        assertEquals(48_000, clip.sampleRate)
        assertClose(expected, clip.samples, "float32 48 кГц")
    }

    @Test
    fun decodes24BitPcm() {
        val clip = decoder.decode(resource("media/mono16k_pcm24.wav"))
        val expected = resourceFloats("media/mono16k_pcm24.f32")

        assertEquals(16_000, clip.sampleRate)
        assertClose(expected, clip.samples, "PCM24")
    }

    @Test
    fun rejectsTruncatedHeader() {
        val error = assertThrows(MediaFormatException::class.java) {
            decoder.decode(resource("media/truncated.wav"))
        }
        assertTrue(error.message.orEmpty().isNotEmpty())
    }

    @Test
    fun rejectsUnsupportedCodec() {
        val error = assertThrows(MediaFormatException::class.java) {
            decoder.decode(resource("media/alaw.wav"))
        }
        assertTrue(
            "сообщение должно называть код формата: ${error.message}",
            error.message.orEmpty().contains("формат"),
        )
    }

    @Test
    fun rejectsGarbage() {
        assertThrows(MediaFormatException::class.java) {
            decoder.decode(ByteArray(64) { 0x2A })
        }
    }

    private fun assertClose(expected: FloatArray, actual: FloatArray, label: String) {
        var maxDiff = 0f
        for (index in expected.indices) {
            val diff = kotlin.math.abs(expected[index] - actual[index])
            if (diff > maxDiff) maxDiff = diff
        }
        println("$label: максимальное расхождение $maxDiff")
        assertTrue("$label: расхождение $maxDiff больше 1e-6", maxDiff <= 1e-6f)
    }

    private fun resource(path: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }

    private fun resourceFloats(path: String): FloatArray {
        val bytes = resource(path)
        require(bytes.size % 4 == 0) { "$path: размер не кратен 4" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }
}
