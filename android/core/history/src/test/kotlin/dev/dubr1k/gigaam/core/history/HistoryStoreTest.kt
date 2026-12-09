package dev.dubr1k.gigaam.core.history

import dev.dubr1k.gigaam.core.asr.TranscriptSegment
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
}
