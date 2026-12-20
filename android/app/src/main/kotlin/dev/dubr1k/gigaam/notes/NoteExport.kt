package dev.dubr1k.gigaam.notes

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class NoteFormat(val extension: String, val mime: String) {
    TXT("txt", "text/plain"),
    MD("md", "text/markdown"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    fun write(note: Note, output: OutputStream) {
        if (this != DOCX) {
            val prefix = if (this == MD) "# " else ""
            if (note.title.isNotBlank()) output.write("$prefix${note.title}\n\n".toByteArray())
            output.write(note.body.toByteArray())
            return
        }
        ZipOutputStream(output).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            entry("[Content_Types].xml", """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>""")
            entry("_rels/.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>""")
            zip.putNextEntry(ZipEntry("word/document.xml"))
            val writer = zip.bufferedWriter()
            writer.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")
            fun paragraph(text: String, heading: Boolean = false) {
                writer.write("<w:p><w:r>")
                if (heading) writer.write("""<w:rPr><w:b/><w:sz w:val="32"/></w:rPr>""")
                writer.write("""<w:t xml:space="preserve">""")
                writer.write(text.filter { it == '\t' || it in ' '..'\uFFFD' }
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                writer.write("</w:t></w:r></w:p>")
            }
            if (note.title.isNotBlank()) paragraph(note.title, true)
            note.body.lineSequence().forEach { paragraph(it) }
            writer.write("</w:body></w:document>")
            writer.flush()
            zip.closeEntry()
        }
    }
}
