package dev.dubr1k.gigaam.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

/**
 * Ресемплер проверяется двумя способами: длиной и отношением сигнал/шум.
 *
 * Побитового совпадения с torchaudio ждать не нужно — эталон считает другой
 * фильтр. Критерий — насколько результат отличается от эталона по энергии,
 * плюс отдельная проверка на чистом синусе.
 */
class ResamplerTest {

    private val resampler = Resampler()

    @Test
    fun sameRateReturnsCopy() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f)
        val output = resampler.resample(input, 16_000, 16_000)

        assertEquals(16_000, output.sampleRate)
        assertArrayEquals(input, output.samples, 0f)
        assertTrue("возвращается копия, а не тот же массив", input !== output.samples)
    }

    @Test
    fun emptyInputGivesEmptyOutput() {
        val output = resampler.resample(FloatArray(0), 48_000, 16_000)
        assertEquals(0, output.samples.size)
        assertEquals(16_000, output.sampleRate)
    }

    @Test
    fun durationIsPreserved() {
        val input = FloatArray(48_000) { (0.5 * sin(2 * PI * 100 * it / 48_000.0)).toFloat() }
        val output = resampler.resample(input, 48_000, 16_000)

        assertEquals(16_000, output.samples.size)
        assertEquals(1.0, output.durationSeconds, 1e-3)
    }

    @Test
    fun sineSurvivesDownsampling() {
        val frequency = 1_000.0
        val input = FloatArray(48_000) { (0.5 * sin(2 * PI * frequency * it / 48_000.0)).toFloat() }
        val output = resampler.resample(input, 48_000, 16_000)

        val reference = FloatArray(16_000) { (0.5 * sin(2 * PI * frequency * it / 16_000.0)).toFloat() }
        // Края отбрасываем: у границ окно недобирает сэмплы.
        val snr = snr(reference, output.samples, from = 100, to = 16_000 - 100)
        println("синус 1 кГц, 48 → 16 кГц: SNR $snr дБ")
        assertTrue("SNR $snr дБ ниже 60", snr >= 60.0)
    }

    @Test
    fun matchesTorchaudioOnRealRecordingWithinReasonableSnr() {
        val decoded = WavDecoder().decode(resource("media/stereo44k_pcm16.wav"))
        val expected = resourceFloats("media/stereo44k_resampled16k.f32")

        val output = resampler.resample(decoded.samples, decoded.sampleRate, Resampler.TARGET_RATE)

        assertEquals(16_000, output.sampleRate)
        assertEquals(expected.size, output.samples.size)
        val snr = snr(expected, output.samples, from = 200, to = expected.size - 200)
        println("стерео 44,1 → 16 кГц против torchaudio: SNR $snr дБ")
        assertTrue("SNR $snr дБ ниже 25", snr >= 25.0)
    }

    private fun snr(reference: FloatArray, actual: FloatArray, from: Int, to: Int): Double {
        var signal = 0.0
        var noise = 0.0
        for (index in from until to) {
            val ref = reference[index].toDouble()
            val diff = ref - actual[index]
            signal += ref * ref
            noise += diff * diff
        }
        return 10.0 * log10(signal / maxOf(noise, 1e-20))
    }

    private fun resource(path: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "нет ресурса $path" }
            .use { it.readBytes() }

    private fun resourceFloats(path: String): FloatArray {
        val bytes = resource(path)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }
    }
}
