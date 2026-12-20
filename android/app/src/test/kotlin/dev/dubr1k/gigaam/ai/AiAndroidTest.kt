package dev.dubr1k.gigaam.ai

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiAndroidTest {
    @Test fun catalogFiltersAndDoesNotGuessFree() {
        val models = parseCatalog("""{"data":[{"id":"gpt-4"},{"id":"text-embedding-3-small"},
            {"id":"image","architecture":{"output_modalities":["image"]}},
            {"id":"cheap","context_length":8192,"pricing":{"prompt":"0","completion":"0"}}]}""")
        assertEquals(setOf("cheap", "gpt-4"), models.map { it.id }.toSet())
        assertEquals("cheap", models.single { it.free }.id)
        assertEquals(8192, models.single { it.free }.context)
    }

    @Test fun endpointIsolationAndPromptRoundTrip() {
        val store = AiStore(RuntimeEnvironment.getApplication())
        val model = AiModel("base", 16384, 0.0, 0.0)
        store.cache(ROUTER, listOf(model))
        store.select(ROUTER, model)
        store.star(ROUTER, setOf("base"))
        assertEquals(listOf(model), store.cached(ROUTER))
        assertTrue(store.cached(OPEN_AI).isEmpty())
        assertTrue(store.favorites(OPEN_AI).isEmpty())
        assertNull(store.selected(OPEN_AI))
        val custom = Prompt("mine", "Custom", "Translate: {language}", false)
        store.prompts = listOf(custom) + store.defaults()
        store.primary = custom.id
        val other = AiStore(RuntimeEnvironment.getApplication())
        assertEquals(custom, other.prompts.first())
        assertEquals(11, other.prompts.size)
        other.prompts = other.prompts.drop(1)
        assertEquals("0", other.primary)
    }

    @Test fun notesKeepTheirOwnHistoryAndResumeOriginalSelection() {
        val context = RuntimeEnvironment.getApplication()
        val owner = java.util.UUID.randomUUID().toString()
        val first = AiStore(context, owner)
        val id = first.begin("excerpt", Draft(ROUTER, AiModel("chat"), "brief", "task", false))
        first.append(id, "partial")
        val second = AiStore(context, java.util.UUID.randomUUID().toString())
        assertTrue(second.entries("excerpt").isEmpty())
        assertTrue(AiStore(context).entries("excerpt").isEmpty())
        val reopened = AiStore(context, owner)
        assertEquals(id, reopened.entries("edited").single().id)
        assertEquals("excerpt", reopened.resumeSource(id, "edited"))
        reopened.removeNoteHistory()
        assertTrue(first.entries("excerpt").isEmpty())
    }

    @Test fun localVersionsAndCheckpointSurviveReopen() {
        val store = AiStore(RuntimeEnvironment.getApplication())
        assertFalse(store.enabled)
        val job = Draft("https://example.org/v1", AiModel("chat"), "brief", "task", false)
        val id = store.begin("first", job)
        store.append(id, "partial")
        val reopened = AiStore(RuntimeEnvironment.getApplication())
        assertEquals(listOf("partial"), reopened.readParts(id))
        assertTrue(reopened.entries("other").isEmpty())
        assertEquals(job, reopened.entries("first").single().draft)
        reopened.finish(id, "final")
        reopened.finish(reopened.begin("first", job), "edited")
        assertEquals(setOf("final", "edited"), reopened.entries("first").map { reopened.result(it.id) }.toSet())
    }
}