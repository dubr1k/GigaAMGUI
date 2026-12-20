package dev.dubr1k.gigaam.core.media

import org.junit.Assert.*
import org.junit.Test

class MicSignalTest {
    @Test fun stationaryHumDoesNotKeepSpeechWindowOpen() {
        val detector = MicDetector()
        val hum = ShortArray(1600) { (100 * kotlin.math.sin(it * Math.PI / 80)).toInt().toShort() }
        val settings = MicSettings()
        repeat(30) { detector.inspect(hum, hum.size, settings) }
        repeat(10) { assertFalse(detector.inspect(hum, hum.size, settings).speech) }
        val voice = ShortArray(1600) { (270 * kotlin.math.sin(it / 8.0)).toInt().toShort() }
        assertTrue(detector.inspect(voice, voice.size, settings).speech)
    }

    @Test fun quietRecordingPassesWhereFixedGateDroppedEveryBlock() {
        val wav = java.io.File("../asr/src/test/resources/asr/liquid_smoke.wav")
        val bytes = javax.sound.sampled.AudioSystem.getAudioInputStream(wav).use { it.readAllBytes() }
        val samples = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val detector = MicDetector()
        val settings = MicSettings()
        var detected = 0
        while (samples.hasRemaining()) {
            val block = ShortArray(minOf(1600, samples.remaining())) { (samples.get() / 32).toShort() }
            val rms = kotlin.math.sqrt(block.sumOf { it.toDouble() * it } / block.size) / 32768
            assertTrue(rms < 0.012)
            if (detector.inspect(block, block.size, settings).speech) detected++
        }
        assertTrue(detected >= 30)
        repeat(30) { assertFalse(detector.inspect(ShortArray(1600), 1600, settings).speech) }
    }

    @Test fun followsBackgroundWithoutTreatingQuietVoiceAsNoise() {
        val detector = MicDetector()
        fun frame(amplitude: Short) = detector.inspect(ShortArray(1600) { amplitude }, 1600, MicSettings())
        repeat(30) { assertFalse(frame(29).speech) }
        val voice = frame(132)
        assertTrue(voice.speech)
        assertTrue(voice.noiseDb in -63..-59)
        assertTrue(voice.gainDb in 1..24)
        assertFalse(frame(0).speech)
    }

    @Test fun stationaryBroadbandNoiseDoesNotOpenGateAndVoiceIsNotLearntAsNoise() {
        val random = kotlin.random.Random(1)
        val detector = MicDetector()
        repeat(50) {
            val background = ShortArray(1600) { random.nextInt(-120, 121).toShort() }
            assertFalse(detector.inspect(background, background.size, MicSettings()).speech)
        }
        val vowel = ShortArray(1600) { (300 * kotlin.math.sin(it / 8.0)).toInt().toShort() }
        repeat(60) { assertTrue(detector.inspect(vowel, vowel.size, MicSettings()).speech) }
    }

    @Test fun manualGainThresholdAndLimiterDoNotModifySource() {
        val raw = shortArrayOf(100, -100, Short.MIN_VALUE)
        val detector = MicDetector()
        val manual = MicSettings(autoGain = false, autoThreshold = false, thresholdDb = -40)
        assertFalse(detector.inspect(raw, 2, manual).speech)
        val boosted = manual.copy(gainDb = 18)
        assertTrue(detector.inspect(raw, 2, boosted).speech)
        val clipped = detector.inspect(raw, 3, boosted)
        assertTrue(clipped.limited)
        assertTrue(clipped.scale < 1f)
        assertArrayEquals(shortArrayOf(100, -100, Short.MIN_VALUE), raw)
        assertEquals(24, boosted.copy(gainDb = 100).bounded().gainDb)
        assertEquals(0, boosted.copy(gainDb = -1).bounded().gainDb)
    }
}