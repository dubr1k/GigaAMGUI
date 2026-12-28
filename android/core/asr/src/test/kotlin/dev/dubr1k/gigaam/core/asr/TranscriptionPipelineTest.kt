package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource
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
        override fun speechProbabilities(clip: PcmSource): FloatArray = probabilities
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

    @Test fun continuousSpeechDoesNotLoseTailAfterForcedVadCut() {
        val result = TranscriptionPipeline(RecordingRecognizer(), vad = FixedVad(FloatArray(626) { 1f }))
            .transcribe(clip(20.025))
        assertEquals(20.025, result.segments.last().endSeconds, 0.0)
        assertTrue(result.segments.zipWithNext().all { (left, right) -> left.endSeconds == right.startSeconds })
    }

    @Test fun shortTailIsAttachedToTheLastWindow() {
        val result = TranscriptionPipeline(RecordingRecognizer()).transcribe(clip(40.125))
        assertEquals(2, result.segments.size)
        assertEquals(40.125, result.segments.last().endSeconds, 0.0)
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

    @Test
    fun translatesLocalWordTimestampsToAbsoluteMilliseconds() {
        assertEquals(20_950L, TranscriptionPipeline.absoluteMs(20_000L, 950L))

        val timedRecognizer = object : Recognizer {
            override fun recognize(features: Array<FloatArray>): RecognitionResult {
                val text = "Да, да"
                val localWords = listOf(
                    TimedWord(startMs = 300L, endMs = 510L, fromUtf16 = 0, toUtf16 = 3),
                    TimedWord(startMs = 950L, endMs = 1150L, fromUtf16 = 4, toUtf16 = 6),
                )
                return RecognitionResult(
                    tokens = intArrayOf(1, 2),
                    text = text,
                    inputFrames = features.size,
                    outputFrames = features.size / 4,
                    tokenStartFrames = intArrayOf(7, 23),
                    words = localWords,
                )
            }
        }
        // Второй регион начинается ровно с 20.0 с (кадр 625 * 32 мс = 20000 мс).
        val transcript = TranscriptionPipeline(
            recognizer = timedRecognizer,
            vad = FixedVad(twoSpeechSpans()),
        ).transcribe(clip(30.08))

        assertEquals(2, transcript.segments.size)
        val second = transcript.segments[1]
        assertEquals(2, second.words.size)
        val expectedSecondStart = (second.startSeconds * 1000.0).toLong() + 950L
        assertEquals(expectedSecondStart, second.words[1].startMs)
        assertEquals("да", second.text.substring(second.words[1].fromUtf16, second.words[1].toUtf16))
    }

    @Test
    fun rnntAdvanceExtractorHandlesTwoOutputsAndPaddingAndV4SingleOutput() {
        // Multilingual v2: 2 выхода [steps, heads=2, batch=1], padding=-1, общий кадр 10, последний индекс словаря 1023.
        val tokensTensor: Array<Array<LongArray>> = arrayOf(
            arrayOf(longArrayOf(5L), longArrayOf(99L)),
            arrayOf(longArrayOf(1023L), longArrayOf(88L)),
            arrayOf(longArrayOf(-1L), longArrayOf(77L)),
        )
        val framesTensor: Array<Array<LongArray>> = arrayOf(
            arrayOf(longArrayOf(10L), longArrayOf(0L)),
            arrayOf(longArrayOf(10L), longArrayOf(0L)),
            arrayOf(longArrayOf(-1L), longArrayOf(0L)),
        )
        val mlv2 = GigaAmRnntRecognizer.extractTokensAndFrames(tokensTensor, framesTensor, encodedFrames = 25)
        assertEquals(listOf(5, 1023), mlv2.tokens.toList())
        assertEquals(listOf(10, 10), mlv2.frames?.toList())

        // v4: только один выход (framesValue == null) — кадры обязаны быть null, а последний индекс 1023 сохранён.
        val v4 = GigaAmRnntRecognizer.extractTokensAndFrames(tokensTensor, null, encodedFrames = 25)
        assertEquals(listOf(5, 1023), v4.tokens.toList())
        assertEquals(null, v4.frames)
    }
}
