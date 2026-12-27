package dev.dubr1k.gigaam.notes

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.asr.Transcript
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class Note(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val body: String = "",
    val pinned: Boolean = false,
    val modified: Long = System.currentTimeMillis(),
) {
    fun append(text: String) = copy(body = if (body.isBlank()) text else "$body\n\n$text")
}

internal enum class NoteAction(val label: Int) {
    NEW(R.string.note_new), APPEND(R.string.note_append),
    SELECT(R.string.note_select), PROCESS(R.string.note_process),
}

internal fun Transcript.noteLines() = replies().map {
    if (it.speaker.isNullOrBlank()) it.text else "${it.speaker}: ${it.text}"
}

private val noteParagraph = Regex("""[^\r\n]+""")
private val paragraphNumber = Regex("""^\[[1-9][0-9]*] """)

/** Нумеруем непустые строки, не меняя отступы и исходные разделители строк. */
internal fun numberParagraphs(body: String): String {
    var number = 0
    return noteParagraph.replace(body) { match ->
        val line = match.value
        if (line.isBlank()) line
        else "[${++number}] ${line.replaceFirst(paragraphNumber, "")}"
    }
}

internal class NoteStore(private val directory: File) {
    private fun file(id: String) = AtomicFile(File(directory, "${UUID.fromString(id)}.json"))

    var damaged by mutableStateOf(false)
        private set

    fun read(): List<Note> {
        damaged = false
        if (!directory.exists()) return emptyList()
        return checkNotNull(directory.listFiles()).filter { it.extension == "json" }.mapNotNull { item ->
            try {
                val json = JSONObject(file(item.nameWithoutExtension).readFully().toString(Charsets.UTF_8))
                Note(item.nameWithoutExtension, json.getString("title"), json.getString("body"),
                    json.getBoolean("pinned"), json.getLong("modified"))
            } catch (_: Exception) {
                damaged = true
                null
            }
        }.sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.modified })
    }

    fun write(note: Note) {
        val data = JSONObject().put("title", note.title).put("body", note.body)
            .put("pinned", note.pinned).put("modified", note.modified).toString().toByteArray()
        val dest = file(note.id)
        val out = dest.startWrite()
        try {
            out.write(data)
            dest.finishWrite(out)
        } catch (e: Exception) {
            dest.failWrite(out)
            throw e
        }
        check(dest.readFully().contentEquals(data))
    }

    fun delete(note: Note) {
        val dest = file(note.id)
        dest.delete()
        check(!dest.baseFile.exists())
    }
}

internal enum class Page { HOME, LIST, EDIT, PICK, APPEND, AI, SETTINGS }

/** Большие тексты остаются вне Bundle. Запись завершается до смены документа. */
internal class Notebook(context: Context) : ViewModel() {
    private val store = NoteStore(File(context.noBackupFilesDir, "notes"))
    private val app = context.applicationContext
    val damaged get() = store.damaged
    var page by mutableStateOf(Page.HOME)
        private set
    var draft by mutableStateOf<Note?>(null)
        private set
    var items by mutableStateOf<List<Note>?>(null)
        private set
    var input by mutableStateOf("")
        private set
    var lines by mutableStateOf(emptyList<String>())
        private set
    var error by mutableStateOf(false)
        private set
    var dirty by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var leaving by mutableStateOf(false)
        private set
    private var pending: Job? = null
    private var origin = Page.HOME
    private var title = ""

    private fun operation(lockEditor: Boolean = false, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        leaving = lockEditor
        error = false
        viewModelScope.launch {
            try { task() } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) { error = true } finally {
                busy = false
                leaving = false
            }
        }
    }

    private suspend fun persist() {
        val snapshot = draft ?: return
        if (!dirty) return
        withContext(Dispatchers.IO) { store.write(snapshot) }
        if (draft === snapshot) dirty = false
    }

    fun edit(note: Note) {
        if (leaving) return
        draft = note.copy(modified = System.currentTimeMillis())
        dirty = true
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(350)
            while (busy) delay(50)
            flush()
        }
    }

    fun flush() = operation { persist() }

    fun list(append: Boolean = false) {
        if (busy) return
        items = null
        page = if (append) Page.APPEND else Page.LIST
        operation { items = withContext(Dispatchers.IO) { store.read() } }
    }

    fun open(note: Note) {
        if (busy) return
        val append = page == Page.APPEND
        draft = note
        page = Page.EDIT
        if (append) edit(note.append(input))
        input = ""
        lines = emptyList()
    }

    fun route(action: NoteAction, name: String, replies: List<String>) {
        if (busy) return
        title = name
        input = replies.joinToString("\n")
        when (action) {
            NoteAction.SELECT -> { lines = replies; page = Page.PICK }
            NoteAction.APPEND -> list(true)
            NoteAction.PROCESS -> process(input)
            NoteAction.NEW -> saveResult(input, name)
        }
    }

    fun choose(action: NoteAction, replies: List<String>) = route(action, title, replies)

    fun saveResult(text: String, name: String = "") {
        if (busy) return
        open(Note(title = name, body = text))
        edit(checkNotNull(draft))
        flush()
    }

    fun process(text: String) = operation(lockEditor = true) {
        persist()
        origin = page
        input = text
        page = Page.AI
    }

    fun settings() { origin = page; page = Page.SETTINGS }

    fun remove() = operation(lockEditor = true) {
        pending?.cancel()
        val current = checkNotNull(draft)
        withContext(Dispatchers.IO) {
            dev.dubr1k.gigaam.ai.AiStore(app, current.id).removeNoteHistory()
            store.delete(current)
        }
        dirty = false
        draft = null
        page = Page.LIST
        items = null
        items = withContext(Dispatchers.IO) { store.read() }
    }

    fun back() {
        if (busy) return
        when (page) {
            Page.EDIT -> operation(lockEditor = true) {
                persist()
                val loaded = withContext(Dispatchers.IO) { store.read() }
                draft = null
                items = loaded
                page = Page.LIST
            }
            Page.AI, Page.SETTINGS -> { page = origin; input = "" }
            Page.APPEND -> page = if (lines.isEmpty()) Page.HOME else Page.PICK
            else -> { page = Page.HOME; items = null; lines = emptyList(); input = "" }
        }
    }
}
