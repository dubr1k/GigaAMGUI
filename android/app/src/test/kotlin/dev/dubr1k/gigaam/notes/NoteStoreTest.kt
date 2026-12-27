package dev.dubr1k.gigaam.notes

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun numberingPreservesWhitespaceAndSpeakerLabels() {
        assertEquals("", numberParagraphs(""))
        assertEquals(" \t\n\r\n", numberParagraphs(" \t\n\r\n"))
        val source = "\r\n  А: Один  \r\n\t \rБ: Два\n[00:02] Три\n\n"
        val expected = "\r\n[1]   А: Один  \r\n\t \r[2] Б: Два\n[3] [00:02] Три\n\n"
        assertEquals(expected, numberParagraphs(source))
        assertEquals(expected, numberParagraphs(expected))
    }

    @Test fun renumberAfterInsertAndDelete() {
        assertEquals("[1] Новый\n[2] Один\n\n[3] Четыре",
            numberParagraphs("Новый\n[1] Один\n\n[4] Четыре"))
    }

    @Test fun storeByIdAndAppendWithoutReplacingOriginal() {
        val store = NoteStore(folder.root)
        val first = Note(title = "Встреча", body = "Один", modified = 10)
        val second = Note(title = first.title, body = "Два", modified = 20)
        store.write(first)
        store.write(second)
        assertEquals(listOf(second, first), store.read())
        val changed = first.append(second.body).copy(pinned = true)
        store.write(changed)
        assertEquals("Один\n\nДва", changed.body)
        assertEquals(listOf(changed, second), NoteStore(folder.root).read())
        store.delete(changed)
        assertEquals(listOf(second), store.read())
    }

    @Test fun damagedNoteDoesNotHideHealthyOnes() {
        val store = NoteStore(folder.root)
        val healthy = Note(body = "ok")
        store.write(healthy)
        val broken = folder.newFile("${java.util.UUID.randomUUID()}.json")
        broken.writeText("{")
        assertEquals(listOf(healthy), store.read())
        assertTrue(broken.exists())
    }

    @Test fun exportUnicodeAndMarkup() {
        val note = Note(title = "Совет & отчёт", body = "Цена < 5\n\nТест 😀")
        fun bytes(format: NoteFormat) = ByteArrayOutputStream().also { format.write(note, it) }.toByteArray()
        assertEquals("${note.title}\n\n${note.body}", String(bytes(NoteFormat.TXT)))
        assertEquals("# ${note.title}\n\n${note.body}", String(bytes(NoteFormat.MD)))
        val entries = mutableListOf<String>()
        ZipInputStream(bytes(NoteFormat.DOCX).inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries.add(entry.name)
                val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.readBytes().inputStream())
                if (entry.name == "word/document.xml") {
                    val paragraphs = doc.getElementsByTagName("w:p")
                    assertEquals(4, paragraphs.length)
                    assertEquals(note.title, paragraphs.item(0).textContent)
                    assertEquals(note.body, (1..3).joinToString("\n") { paragraphs.item(it).textContent })
                }
            }
        }
        assertEquals(listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml"), entries)
    }
}
