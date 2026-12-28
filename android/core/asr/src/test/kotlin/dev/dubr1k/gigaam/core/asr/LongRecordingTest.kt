package dev.dubr1k.gigaam.core.asr

import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.media.PcmSource
import dev.dubr1k.gigaam.core.media.PcmSpool
import dev.dubr1k.gigaam.core.media.Resampler
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LongRecordingTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun ninetyMinutesReachTheLastWord() {
        val second = FloatArray(16_000)
        val clip = PcmSpool.decode(folder.root, Resampler(), 16_000) { sink ->
            repeat(90 * 60) { index ->
                second.fill(if (index == 0 || index in 59..61 || index == 5399) 1f else 0f)
                sink.append(second, 1, 16_000)
            }
        }
        val events = mutableListOf<TranscriptSegment>()
        val progress = mutableListOf<Double>()
        val detector = object : VadDetector {
            override val frameDurationSeconds = VadSegmentation.FRAME_DURATION_SECONDS
            override fun speechProbabilities(clip: PcmSource) = frameProbabilities(clip) { frame -> frame.last() }
        }
        val recognizer = object : Recognizer {
            override fun recognize(features: Array<FloatArray>) = RecognitionResult(
                intArrayOf(1), "да", features.size, 1, words = listOf(TimedWord(50, 200, 0, 2)),
            )
        }
        val transcript = clip.use {
            val checked = object : PcmSource by clip {
                override fun read(from: Int, to: Int): FloatArray {
                    assertTrue(to - from <= 22 * sampleRate)
                    return clip.read(from, to)
                }
            }
            TranscriptionPipeline(recognizer, vad = detector).transcribe(checked, object : TranscriptionListener {
                override fun onSegment(segment: TranscriptSegment) { events.add(segment) }
                override fun onProgress(processedSeconds: Double) { progress.add(processedSeconds) }
            })
        }
        assertEquals(5400.0, transcript.durationSeconds, 0.0)
        assertEquals(3, events.size)
        assertEquals(events, transcript.segments)
        assertEquals(events.map { it.endSeconds }, progress)
        assertTrue(events[1].startSeconds < 59.0 && events[1].endSeconds >= 62.0)
        assertEquals(5400.0, events.last().endSeconds, 0.0)
        assertEquals(5_398_996L, events.last().words.single().startMs)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun vadKeepsContextAndPadsOnlyTheLastFrame() {
        val values = FloatArray(2 * 16384 + 13) { it.toFloat() + 1 }
        var frameIndex = 0
        val probabilities = frameProbabilities(AudioClip(values, 16_000)) { frame ->
            val offset = frameIndex++ * 512 - 64
            val expected = FloatArray(576) { values.getOrElse(offset + it) { 0f } }
            assertArrayEquals(expected, frame, 0f)
            0.5f
        }
        assertEquals(65, probabilities.size)
    }
}
