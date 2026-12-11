package dev.dubr1k.gigaam.core.models

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/**
 * Проверка уже лежащих на диске весов и план догрузки.
 *
 * Файл считается готовым, только если совпали размер и SHA-256: недокачанный
 * файл с правильным именем — самая частая причина «модель не загрузилась»,
 * и молча использовать его нельзя.
 */
class ModelVerifier(private val directory: File) {

    data class FileState(
        val file: ModelFile,
        val present: Boolean,
        val valid: Boolean,
        /** Сколько байт уже на диске — для докачки с места остановки. */
        val downloadedBytes: Long,
    )

    fun file(name: String): File = File(directory, name)

    fun state(model: ModelFile): FileState {
        val target = file(model.name)
        if (!target.isFile) return FileState(model, present = false, valid = false, downloadedBytes = 0)

        val size = target.length()
        val valid = size == model.sizeBytes && sha256(target).equals(model.sha256, ignoreCase = true)
        return FileState(model, present = true, valid = valid, downloadedBytes = size)
    }

    fun states(files: List<ModelFile> = ModelCatalog.all): List<FileState> = files.map(::state)

    /** Файлы, которые нужно скачать: отсутствующие или с неверным хешем. */
    fun toDownload(files: List<ModelFile> = ModelCatalog.all): List<ModelFile> =
        states(files).filterNot { it.valid }.map { it.file }

    /** Готов ли набор: каждый файл на месте, с совпавшими размером и хешем. */
    fun isReady(files: List<ModelFile> = ModelCatalog.required): Boolean =
        files.all { state(it).valid }

    fun ensureDirectory(): File {
        if (!directory.exists()) directory.mkdirs()
        return directory
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(1 shl 16).use { stream ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    /** Есть ли на диске хоть что-то от файла: сам файл или хвост загрузки. */
    fun hasAnyFile(name: String): Boolean = entriesOf(name).any(::exists)

    /** Куда пишется файл до проверки: `<имя>.part`. */
    fun partFile(name: String): File = File(directory, name + PART_SUFFIX)

    /** Архив сжатых весов: `<имя>.gz.part`. */
    fun archivePartFile(name: String): File = File(directory, name + ARCHIVE_PART_SUFFIX)

    /**
     * Удаляет файл модели вместе с недокачанными хвостами (`.part`, `.gz.part`).
     *
     * Удаляется ровно то, что названо, и ничего больше: путь из имени не
     * склеивается, каталоги не трогаются, а символическая ссылка снимается как
     * ссылка — её цель остаётся на месте. Возвращает true, если что-то удалено.
     */
    fun delete(name: String): Boolean {
        if (!isPlainName(name)) return false
        var removed = false
        for (entry in entriesOf(name)) {
            if (!exists(entry)) continue
            if (Files.isDirectory(entry.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            if (Files.deleteIfExists(entry.toPath())) removed = true
        }
        return removed
    }

    /** Файл и его хвосты загрузки: имена те же, что берёт ModelDownloader. */
    private fun entriesOf(name: String): List<File> =
        listOf(File(directory, name), partFile(name), archivePartFile(name))

    /** Только голое имя: без каталогов и `..` — иначе удалять нечего. */
    private fun isPlainName(name: String): Boolean =
        name.isNotBlank() && name == File(name).name && name != "." && name != ".."

    private fun exists(file: File): Boolean =
        Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private companion object {
        const val PART_SUFFIX = ".part"
        const val ARCHIVE_PART_SUFFIX = ".gz.part"
    }
}

/**
 * Файлы из набора, которые не нужны ни одной модели из [models].
 *
 * Удалять можно только такие: общий энкодер или VAD, на который завязана
 * соседняя модель, после удаления оставил бы её без весов.
 */
fun unsharedFiles(
    files: List<ModelFile>,
    models: List<AsrModelSpec> = ModelCatalog.models,
): List<ModelFile> {
    val shared = models.flatMapTo(HashSet()) { spec -> spec.files.map { it.name } }
    return files.filterNot { it.name in shared }
}

/** Что модель занимает на диске одна: её файлы без общих с другими моделями. */
fun exclusiveFiles(
    spec: AsrModelSpec,
    models: List<AsrModelSpec> = ModelCatalog.models.filterNot { it.key == spec.key },
): List<ModelFile> = unsharedFiles(spec.files, models)
