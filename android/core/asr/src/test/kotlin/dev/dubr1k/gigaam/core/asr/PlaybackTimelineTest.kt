package dev.dubr1k.gigaam.core.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.roundToLong

class PlaybackTimelineTest {

    private fun loadFixture(): JsonObject {
        val candidates = listOf(
            File("../../../tests/fixtures/transcript_playback.json"),
            File("../../tests/fixtures/transcript_playback.json"),
            File("../tests/fixtures/transcript_playback.json"),
            File("tests/fixtures/transcript_playback.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Не найден tests/fixtures/transcript_playback.json из ${File(".").absolutePath}")
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun buildTimelineFromUtterances(utterances: JsonArray): PlaybackTimeline {
        val segments = utterances.map { elem ->
            val obj = elem.jsonObject
            val text = obj["transcription"]!!.jsonPrimitive.content
            val bounds = obj["boundaries"]!!.jsonArray
            val startSec = bounds[0].jsonPrimitive.double
            val endSec = bounds[1].jsonPrimitive.double
            val speaker = obj["speaker"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
            val startMs = (startSec * 1000.0).roundToLong().coerceAtLeast(0L)
            val endMs = (endSec * 1000.0).roundToLong().coerceAtLeast(startMs)
            val rawWords = obj["words"]?.jsonArray?.map { wElem ->
                val w = wElem.jsonObject
                RawTimedWord(
                    text = w["text"]!!.jsonPrimitive.content,
                    startMs = (w["start"]!!.jsonPrimitive.double * 1000.0).roundToLong(),
                    endMs = (w["end"]!!.jsonPrimitive.double * 1000.0).roundToLong(),
                    origin = WordOrigin.fromWire(w["origin"]?.jsonPrimitive?.content),
                )
            } ?: emptyList()
            val matched = PlaybackTimeline.matchWordSpans(text, rawWords, startMs, endMs)
            TranscriptSegment(
                startSeconds = startSec,
                endSeconds = endSec,
                text = text,
                speaker = speaker,
                words = matched,
            )
        }
        return PlaybackTimeline.fromSegments(segments)
    }

    private fun assertCaseMatchesFixture(caseObj: JsonObject) {
        val timeline = buildTimelineFromUtterances(caseObj["utterances"]!!.jsonArray)
        val expectedSegments = caseObj["expectedSegments"]!!.jsonArray
        assertEquals(expectedSegments.size, timeline.segments.size)

        for (i in expectedSegments.indices) {
            val exp = expectedSegments[i].jsonObject
            val act = timeline.segments[i]
            assertEquals(exp["id"]!!.jsonPrimitive.int, act.id)
            assertEquals(exp["startMs"]!!.jsonPrimitive.long, act.startMs)
            assertEquals(exp["endMs"]!!.jsonPrimitive.long, act.endMs)
            assertEquals(exp["text"]!!.jsonPrimitive.content, act.text)
            val expSpeaker = exp["speaker"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
            assertEquals(expSpeaker, act.speaker)

            val expWords = exp["words"]!!.jsonArray
            assertEquals(expWords.size, act.words.size)
            for (wi in expWords.indices) {
                val ew = expWords[wi].jsonObject
                val aw = act.words[wi]
                assertEquals(ew["startMs"]!!.jsonPrimitive.long, aw.startMs)
                assertEquals(ew["endMs"]!!.jsonPrimitive.long, aw.endMs)
                assertEquals(ew["fromUtf16"]!!.jsonPrimitive.int, aw.fromUtf16)
                assertEquals(ew["toUtf16"]!!.jsonPrimitive.int, aw.toUtf16)
                assertEquals(ew["origin"]!!.jsonPrimitive.content, aw.origin.wireValue)
            }
        }

        caseObj["targetChecks"]?.jsonArray?.forEach { elem ->
            val check = elem.jsonObject
            val segId = check["segmentId"]!!.jsonPrimitive.int
            val wordIdx = check["wordIndex"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.int
            val resolved = timeline.target(segId, wordIdx)
            assertNotNull(resolved)
            assertEquals(check["expectedStartMs"]!!.jsonPrimitive.long, resolved!!.startMs)
            val expectedLevel = if (check["expectedLevel"]!!.jsonPrimitive.content == "word") {
                TargetLevel.WORD
            } else {
                TargetLevel.SEGMENT
            }
            assertEquals(expectedLevel, resolved.level)
        }

        caseObj["activeChecks"]?.jsonArray?.forEach { elem ->
            val check = elem.jsonObject
            val posMs = check["positionMs"]!!.jsonPrimitive.long
            val expElem = check["expected"]
            val actual = timeline.active(posMs)
            if (expElem == null || expElem is JsonNull) {
                assertNull("positionMs=$posMs", actual)
            } else {
                val arr = expElem.jsonArray
                val expSeg = arr[0].jsonPrimitive.int
                val expWord = arr[1].takeUnless { it is JsonNull }?.jsonPrimitive?.int
                assertEquals("positionMs=$posMs", ActivePosition(expSeg, expWord), actual)
            }
        }
    }

    @Test
    fun `matches shared fixture across all playback scenarios`() {
        val cases = loadFixture()["cases"]!!.jsonObject
        listOf(
            "repeated_word_and_silence",
            "emoji_prefix_non_bmp",
            "multiple_speakers",
            "no_words_segment_only",
            "invalid_word_boundaries",
            "aligned_origin",
        ).forEach { name ->
            assertCaseMatchesFixture(cases[name]!!.jsonObject)
        }
    }

    @Test
    fun `second occurrence and silence matrix`() {
        val cases = loadFixture()["cases"]!!.jsonObject
        val repeated = cases["repeated_word_and_silence"]!!.jsonObject
        val timeline = buildTimelineFromUtterances(repeated["utterances"]!!.jsonArray)

        assertEquals(950L, timeline.target(0, 1)?.startMs)
        assertEquals(ActivePosition(0, 1), timeline.active(950L))
        assertNull(timeline.active(1150L))
        assertNull(timeline.active(1800L))
        assertEquals(950L, timeline.targetAtUtf16(0, 4)?.startMs)
        assertEquals(300L, timeline.targetAtUtf16(0, 0)?.startMs)
        assertEquals(TargetLevel.SEGMENT, timeline.targetAtUtf16(0, 3)?.level)
    }

    @Test
    fun `duplicate filenames keep independent timelines`() {
        val cases = loadFixture()["cases"]!!.jsonObject
        val files = cases["duplicate_filenames"]!!.jsonObject["files"]!!.jsonArray
        val byId = files.associate { elem ->
            val obj = elem.jsonObject
            obj["fileId"]!!.jsonPrimitive.content to buildTimelineFromUtterances(obj["utterances"]!!.jsonArray)
        }
        assertEquals(950L, byId["file-a"]!!.target(0, 1)?.startMs)
        assertEquals(1420L, byId["file-b"]!!.target(0, 1)?.startMs)
        assertTrue(byId["file-a"]!!.hasWordTimestamps)
    }

    @Test
    fun `segment only mode reports no word timestamps`() {
        val cases = loadFixture()["cases"]!!.jsonObject
        val timeline = buildTimelineFromUtterances(
            cases["no_words_segment_only"]!!.jsonObject["utterances"]!!.jsonArray,
        )
        assertFalse(timeline.hasWordTimestamps)
    }
}
