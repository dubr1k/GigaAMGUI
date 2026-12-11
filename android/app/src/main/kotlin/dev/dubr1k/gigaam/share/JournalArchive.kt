package dev.dubr1k.gigaam.share

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Откуда берутся байты элемента архива. */
internal sealed interface ArchiveSource {
    /**
     * Запись журнала: WAV может быть в сотни мегабайт, поэтому он копируется
     * потоком и никогда не оказывается целиком в куче.
     */
    class FileBytes(val file: File) : ArchiveSource

    /** Готовая расшифровка: текст уже в памяти и по размеру несопоставим со звуком. */
    class Text(val value: String) : ArchiveSource
}

internal data class ArchiveEntry(val name: String, val source: ArchiveSource)

/**
 * Запрос на элемент архива: имя, которое видит пользователь, и источник байтов.
 * Имя здесь ещё небезопасно — его нормализует [JournalArchive.plan].
 */
internal data class ArchiveRequest(
    val displayName: String,
    val extension: String,
    val source: ArchiveSource,
    /** Подставляется вместо пустого или целиком недопустимого имени. */
    val fallbackStem: String = JournalArchive.DEFAULT_STEM,
)

/**
 * Собирает плоский zip: все имена — один уровень, без каталогов, без `..`,
 * без совпадений. Такая раскладка распаковывается любым архиватором и на
 * Windows, где `a.wav` и `A.wav` — один и тот же файл.
 */
internal object JournalArchive {

    const val DEFAULT_STEM = "item"
    const val MAX_STEM_LENGTH = 60

    private val ILLEGAL = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
    private val SPACES = Regex("\\s+")
    private val WINDOWS_RESERVED = Regex("(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?$")

    fun plan(requests: List<ArchiveRequest>): List<ArchiveEntry> {
        val used = HashSet<String>()
        return requests.map { request ->
            val stem = safeStem(request.displayName, request.extension, request.fallbackStem)
            ArchiveEntry(uniqueName(stem, request.extension, used), request.source)
        }
    }

    /** Имя без каталогов и служебных символов: берём последний сегмент и вычищаем остальное. */
    fun safeStem(raw: String, extension: String, fallback: String = DEFAULT_STEM): String {
        val leaf = raw.substringAfterLast('/').substringAfterLast('\\')
        val filtered = buildString(leaf.length) {
            for (char in leaf) {
                if (!char.isISOControl() && char !in ILLEGAL) append(char)
            }
        }
        var name = filtered.replace(SPACES, " ").trim()
        if (extension.isNotEmpty() && name.endsWith(".$extension", ignoreCase = true)) {
            name = name.dropLast(extension.length + 1)
        }
        // Точки по краям и ведущие точки дают скрытые файлы и `..`: убираем их.
        name = name.trim().trim('.', ' ')
        if (name.length > MAX_STEM_LENGTH) name = name.take(MAX_STEM_LENGTH).trim().trim('.', ' ')
        val safe = name.ifEmpty { fallback }
        return if (WINDOWS_RESERVED.matches(safe)) "_$safe" else safe
    }

    /** `voice.wav`, `voice (2).wav`, … — сравнение без регистра, чтобы Windows не спотыкался. */
    fun uniqueName(stem: String, extension: String, used: MutableSet<String>): String {
        var name = if (extension.isEmpty()) stem else "$stem.$extension"
        var number = 2
        while (!used.add(name.lowercase(Locale.ROOT))) {
            name = if (extension.isEmpty()) "$stem ($number)" else "$stem ($number).$extension"
            number++
        }
        return name
    }

    /**
     * Пишет архив потоком. Пустой список — ошибка: нулевой zip нельзя выдавать
     * за успешный экспорт. Байты звука не буферизуются целиком.
     */
    fun write(destination: OutputStream, entries: List<ArchiveEntry>) {
        require(entries.isNotEmpty()) { "refusing to write an empty archive" }
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        ZipOutputStream(destination).use { zip ->
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry.name))
                when (val source = entry.source) {
                    is ArchiveSource.FileBytes -> source.file.inputStream().use { input ->
                        if (source.file.length() == 0L) throw IOException("Audio file is empty")
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            zip.write(buffer, 0, read)
                        }
                    }
                    is ArchiveSource.Text -> zip.write(source.value.toByteArray(Charsets.UTF_8))
                }
                zip.closeEntry()
            }
        }
    }
}
