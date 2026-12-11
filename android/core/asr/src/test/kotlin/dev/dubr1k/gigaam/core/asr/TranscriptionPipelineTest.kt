package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.media.AudioClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Логика нарезки и склейки проверяется с заглушками: настоящая модель здесь
 * не нужна, важны границы окон, таймкоды и отбрасывание пустых ответов.
 */
class TranscriptionPipelineTest {

    private class RecordingRecognizer : Recognizer {
        val calls = mutableListOf<Int>()

        override fun recognize(features: Array<FloatArray>): RecognitionResult {
            calls += features.size
            return RecognitionResult(IntArray(0), "окно ${features.size}", features.size, features.size / 4)
        }
    }

    private class SilentRecognizer : Recognizer {
        override fun recognize(features: Array<FloatArray>): RecognitionResult =
            RecognitionResult(IntArray(0), "   ", features.size, features.size)
    }

    private class FixedVad(private val probabilities: FloatArray) : VadDetector {
        override val frameDurationSeconds: Double = VadSegmentation.FRAME_DURATION_SECONDS
        override fun speechProbabilities(samples: FloatArray, sampleRate: Int): FloatArray = probabilities
    }

    private fun clip(seconds: Double, rate: Int = 16_000): AudioClip {
        val samples = FloatArray((seconds * rate).toInt()) { index ->
            (0.2 * kotlin.math.sin(index / 20.0)).toFloat()
        }
        return AudioClip(samples, rate)
    }

    @Test
    fun emptyAudioGivesEmptyTranscript() {
        val pipeline = TranscriptionPipeline(RecordingRecognizer())
        val transcript = pipeline.transcribe(AudioClip(FloatArray(0), 16_000))

        assertTrue(transcript.isEmpty)
        assertEquals(0.0, transcript.durationSeconds, 0.0)
    }

    @Test
    fun usesVadRegionsAndKeepsTheirTimecodes() {
        // 16 секунд речи, пауза, ещё 10 секунд: первый кусок перекрывает
        // порог minDuration, поэтому регионы не склеиваются.
        val transcript = TranscriptionPipeline(
            recognizer = RecordingRecognizer(),
            vad = FixedVad(twoSpeechSpans()),
        ).transcribe(clip(30.08))

        assertEquals(2, transcript.segments.size)
        assertEquals(0.0, transcript.segments[0].startSeconds, 1e-6)
        assertTrue(transcript.segments[0].endSeconds <= transcript.segments[1].startSeconds)
    }

    /** 940 кадров по 32 мс: речь 0…16 с, пауза, речь 20…30 с. */
    private fun twoSpeechSpans(): FloatArray {
        val probabilities = FloatArray(940) { 0.05f }
        for (index in 0 until 500) probabilities[index] = 0.9f
        for (index in 625 until 940) probabilities[index] = 0.9f
        return probabilities
    }

    @Test
    fun fallsBackToFixedWindowsWhenVadIsSilent() {
        val recognizer = RecordingRecognizer()
        val pipeline = TranscriptionPipeline(
            recognizer = recognizer,
            vad = FixedVad(FloatArray(40) { 0.0f }),
            fallbackWindowSeconds = 10.0,
        )
        val transcript = pipeline.transcribe(clip(25.0))

        assertEquals(3, transcript.segments.size)
        assertEquals(10.0, transcript.segments[0].endSeconds, 1e-6)
        assertEquals(25.0, transcript.segments[2].endSeconds, 1e-6)
    }

    @Test
    fun splitsLongAudioWithoutVad() {
        val pipeline = TranscriptionPipeline(RecordingRecognizer(), fallbackWindowSeconds = 10.0)
        val transcript = pipeline.transcribe(clip(25.0))

        assertEquals(3, transcript.segments.size)
        assertEquals(25.0, transcript.durationSeconds, 1e-6)
    }

    @Test
    fun dropsSegmentsWithBlankText() {
        val pipeline = TranscriptionPipeline(SilentRecognizer())
        val transcript = pipeline.transcribe(clip(2.0))

        assertTrue("пустые ответы не должны попадать в транскрипт", transcript.segments.isEmpty())
        assertTrue(transcript.isEmpty)
    }

    @Test
    fun joinsSegmentTextsWithSpaces() {
        val transcript = TranscriptionPipeline(RecordingRecognizer(), vad = FixedVad(twoSpeechSpans()))
            .transcribe(clip(30.08))

        val expected = transcript.segments.joinToString(" ") { it.text }
        assertEquals(expected, transcript.text)
    }
}
