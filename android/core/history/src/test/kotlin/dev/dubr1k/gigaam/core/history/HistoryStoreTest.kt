package dev.dubr1k.gigaam.core.history

import dev.dubr1k.gigaam.core.asr.TimedWord
import dev.dubr1k.gigaam.core.asr.TranscriptSegment
import dev.dubr1k.gigaam.core.asr.WordEditMapper
import dev.dubr1k.gigaam.core.asr.WordOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistoryStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun store(): HistoryStore = HistoryStore(File(temp.root, "history"))

    private fun record(id: String, createdAt: Long, text: String = "текст"): HistoryRecord = HistoryRecord(
        id = id,
        fileName = "$id.m4a",
        createdAtMillis = createdAt,
        durationSeconds = 10.0,
        segments = listOf(TranscriptSegment(0.0, 4.0, text, speaker = "Спикер 1")),
    )

    @Test
    fun savesAndReadsBackRecord() {
        val saved = store().save(record("a1", 1_000))
        assertTrue(saved.isFile)

        val loaded = store().load("a1")
        assertEquals("a1", loaded?.id)
        assertEquals("a1.m4a", loaded?.fileName)
        assertEquals(1_000L, loaded?.createdAtMillis)
        assertEquals("Спикер 1", loaded?.segments?.first()?.speaker)
        assertEquals("текст", loaded?.segments?.first()?.text)
        assertEquals(10.0, loaded?.durationSeconds ?: 0.0, 1e-9)
    }

    @Test
    fun listsNewestFirst() {
        val store = store()
        store.save(record("old", 1_000))
        store.save(record("new", 3_000))
        store.save(record("middle", 2_000))

        assertEquals(listOf("new", "middle", "old"), store.list().map { it.id })
    }

    @Test
    fun brokenFileDoesNotBreakListing() {
        val store = store()
        store.save(record("good", 1_000))
        File(temp.root, "history").resolve("broken.json").writeText("{ это не json")

        assertEquals(listOf("good"), store.list().map { it.id })
        assertNull(store.load("broken"))
    }

    @Test
    fun deleteRemovesRecordOnly() {
        val store = store()
        store.save(record("a", 1_000))
        store.save(record("b", 2_000))

        assertTrue(store.delete("a"))
        assertEquals(listOf("b"), store.list().map { it.id })
        assertTrue("повторное удаление — false", !store.delete("a"))
    }

    @Test
    fun clearRemovesEverything() {
        val store = store()
        store.save(record("a", 1_000))
        store.save(record("b", 2_000))

        store.clear()

        assertTrue(store.list().isEmpty())
    }

    @Test
    fun emptyDirectoryGivesEmptyList() {
        assertTrue(HistoryStore(File(temp.root, "нет-такого")).list().isEmpty())
    }

    @Test
    fun recordConvertsBackToTranscript() {
        val transcript = record("a", 1_000).toTranscript()

        assertEquals(1, transcript.segments.size)
        assertEquals(10.0, transcript.durationSeconds, 1e-9)
        assertEquals("текст", transcript.text)
    }

    @Test
    fun loadsOldJsonWithoutWordsAndPersistsWordTimingsAcrossEdits() {
        val store = store()
        store.ensureDirectory()
        // Старый формат (v1) без formatVersion и words.
        val oldJson = """
            {
              "id": "legacy",
              "fileName": "old.wav",
              "createdAt": 1000,
              "durationSeconds": 2.55,
              "segments": [
                {"start": 0.3, "end": 2.55, "text": "Да, да, в пять"}
              ]
            }
        """.trimIndent()
        File(temp.root, "history").resolve("legacy.json").writeText(oldJson)
        val loadedLegacy = store.load("legacy")!!
        assertEquals(HistoryRecord.LEGACY_FORMAT_VERSION, loadedLegacy.formatVersion)
        assertEquals(emptyList<TimedWord>(), loadedLegacy.segments[0].words)

        // Формат v2 с метками слов: список не тащит подробные words, load читает их целиком.
        val seg0Words = listOf(
            TimedWord(300L, 510L, 0, 2, WordOrigin.ASR),
            TimedWord(950L, 1150L, 4, 6, WordOrigin.ASR),
        )
        val seg1Words = listOf(
            TimedWord(3000L, 3550L, 0, 7, WordOrigin.ALIGNED),
        )
        val v2 = HistoryRecord(
            id = "v2",
            fileName = "new.wav",
            createdAtMillis = 2000L,
            durationSeconds = 4.0,
            segments = listOf(
                TranscriptSegment(0.3, 2.55, "Да, да, в пять", "Спикер 1", seg0Words),
                TranscriptSegment(3.0, 4.0, "Отлично", "Спикер 2", seg1Words),
            ),
        )
        store.save(v2)
        assertTrue("list() не читает тяжёлые words", store.list().first { it.id == "v2" }.segments[0].words.isEmpty())
        val reloaded = store.load("v2")!!
        assertEquals(HistoryRecord.CURRENT_FORMAT_VERSION, reloaded.formatVersion)
        assertEquals(seg0Words, reloaded.segments[0].words)
        assertEquals(seg1Words, reloaded.segments[1].words)

        // Правка первого фрагмента не трогает метки второго; однозначные слова сохраняются.
        val editedText = "Да, да, в шесть"
        val editedSeg0Words = WordEditMapper.preserveTimingsOnEdit(
            oldText = reloaded.segments[0].text,
            newText = editedText,
            oldWords = reloaded.segments[0].words,
        )
        val edited = reloaded.copy(
            segments = listOf(
                reloaded.segments[0].copy(text = editedText, words = editedSeg0Words),
                reloaded.segments[1],
            ),
        )
        store.save(edited)
        val afterEdit = store.load("v2")!!
        assertEquals(seg1Words, afterEdit.segments[1].words)
        assertEquals(2, afterEdit.segments[0].words.size)
        assertEquals(300L, afterEdit.segments[0].words[0].startMs)
        assertEquals(950L, afterEdit.segments[0].words[1].startMs)
    }

    @Test
    fun corruptedWordsBlockOpensOriginalTextWithoutFailure() {
        val store = store()
        store.ensureDirectory()
        val damaged = """
            {
              "formatVersion": 2,
              "id": "damaged",
              "fileName": "bad.wav",
              "createdAt": 1000,
              "durationSeconds": 3.0,
              "segments": [
                {"start": 0.3, "end": 2.5, "text": "Исходный текст", "words": [{"startMs": "oops"}]}
              ]
            }
        """.trimIndent()
        File(temp.root, "history").resolve("damaged.json").writeText(damaged)
        val loaded = store.load("damaged")!!
        assertEquals("Исходный текст", loaded.segments[0].text)
        assertTrue(loaded.segments[0].words.isEmpty())
    }
}
