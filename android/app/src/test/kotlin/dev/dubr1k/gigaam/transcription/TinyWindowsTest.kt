package dev.dubr1k.gigaam.transcription

import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.TranscriptionListener
import dev.dubr1k.gigaam.core.media.AudioClip
import dev.dubr1k.gigaam.core.tinyasr.TinyWord
import org.junit.Assert.*
import org.junit.Test

class TinyWindowsTest {
    @Test fun smallTimestampDriftAtSeamDoesNotLoseOrRepeatWords() {
        val clip = AudioClip(FloatArray(16_000 * 65), 16_000)
        for (shift in listOf(-0.02, 0.02)) {
            var first = true
            val result = transcribeTinyWindows(clip, null) { _, _, _ ->
                if (first) {
                    first = false
                    listOf(TinyWord("эхо", 59.8 + shift, 60.2 + shift))
                } else {
                    listOf(TinyWord("эхо", 1.8 - shift, 2.2 - shift), TinyWord("эхо", 2.3, 2.6))
                }
            }
            assertEquals("эхо эхо", result.text)
        }
    }

    @Test fun partialTextArrivesBeforeRecognitionReturns() {
        val clip = AudioClip(FloatArray(16_000 * 4), 16_000)
        val messages = mutableListOf<String>()
        val listener = object : TranscriptionListener {
            override fun onSegment(segment: TranscriptSegment) { messages += segment.text }
            override fun onProgress(processedSeconds: Double) = Unit
        }
        val result = transcribeTinyWindows(clip, listener) { _, _, chunk ->
            val first = listOf(TinyWord("раз", 0.1, 0.4))
            chunk(first)
            assertEquals(listOf("раз"), messages)
            val all = first + TinyWord("два", 0.5, 0.7)
            chunk(all)
            all
        }
        assertEquals("раз два", result.text)
        assertEquals(result.text, messages.joinToString(" "))
    }

    @Test fun overlapBelongsToOneWindowAndLastWordStaysAbsolute() {
        val clip = AudioClip(FloatArray(16_000 * 65), 16_000)
        val messages = mutableListOf<TranscriptSegment>()
        val progress = mutableListOf<Double>()
        val listener = object : TranscriptionListener {
            override fun onSegment(segment: TranscriptSegment) { messages.add(segment) }
            override fun onProgress(processedSeconds: Double) { progress.add(processedSeconds) }
        }
        var calls = 0
        val result = transcribeTinyWindows(clip, listener) { samples, report, _ ->
            report(0f)
            report(1f)
            if (calls++ == 0) {
                assertEquals(62 * clip.sampleRate, samples.size)
                listOf(TinyWord("раз", 59.0, 59.4), TinyWord("два", 59.75, 60.25))
            } else {
                assertEquals(7 * clip.sampleRate, samples.size)
                listOf(TinyWord("раз", 1.0, 1.4), TinyWord("два", 1.75, 2.25), TinyWord("три", 6.5, 7.1))
            }
        }
        assertEquals(2, calls)
        assertEquals("раз два три", result.text)
        assertEquals(result.segments, messages)
        assertEquals(listOf(59000L, 59750L, 64500L), messages.flatMap { it.words }.map { it.startMs })
        assertEquals(65000L, messages.last().words.last().endMs)
        assertEquals(65.0, progress.last(), 0.0)
        assertEquals(progress.sorted(), progress)
    }
}
