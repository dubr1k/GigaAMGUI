package dev.dubr1k.gigaam.models

import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.core.models.ModelFile
import dev.dubr1k.gigaam.core.models.ModelVerifier
import java.io.File
import java.io.RandomAccessFile
import dev.dubr1k.gigaam.text.LocalizedError
import java.net.HttpURLConnection
import java.net.URL

/**
 * Догрузка весов с публичных адресов Hugging Face.
 *
 * Файл пишется в `<имя>.part` и переименовывается только после проверки
 * размера и SHA-256, поэтому оборванная загрузка не превращается в
 * «модель есть, но не грузится». Повторный запуск продолжает с места
 * остановки через `Range`.
 */
class ModelDownloader(private val verifier: ModelVerifier) {

    fun download(
        files: List<ModelFile> = ModelCatalog.all,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ) {
        verifier.ensureDirectory()
        val total = ModelCatalog.totalSize(files)
        var completed = 0L

        for (model in files) {
            if (verifier.state(model).valid) {
                completed += model.sizeBytes
                onProgress(completed, total)
                continue
            }

            val base = completed
            downloadOne(model) { bytes -> onProgress(base + bytes, total) }
            completed += model.sizeBytes
            onProgress(completed, total)
        }
    }

    private fun downloadOne(model: ModelFile, onBytes: (Long) -> Unit) {
        if (model.gzipped) {
            downloadCompressed(model, onBytes)
            return
        }

        val target = verifier.file(model.name)
        val part = verifier.partFile(model.name)
        if (part.isFile && part.length() > model.sizeBytes) part.delete()
        if (target.isFile) target.delete()

        var existing = if (part.isFile) part.length() else 0L

        val connection = open(model.url, existing)
        try {
            if (connection.responseCode == HttpURLConnection.HTTP_OK && existing > 0L) {
                // Сервер не поддержал докачку — начинаем файл заново.
                existing = 0L
                part.delete()
            }

            connection.inputStream.use { input ->
                RandomAccessFile(part, "rw").use { output ->
                    output.setLength(existing)
                    output.seek(existing)
                    val buffer = ByteArray(BUFFER_SIZE)
                    var written = existing
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        onBytes(written)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }

        val size = part.length()
        if (size != model.sizeBytes) {
            throw LocalizedError(
                R.string.error_model_size,
                listOf(model.name, size.toString(), model.sizeBytes.toString()),
            )
        }
        if (!verifier.sha256(part).equals(model.sha256, ignoreCase = true)) {
            part.delete()
            throw LocalizedError(R.string.error_model_damaged, listOf(model.name))
        }

        if (!part.renameTo(target)) throw LocalizedError(R.string.error_model_save, listOf(model.name))
    }

    /**
     * Сжатые веса: качаем архив целиком в `.gz.part`, распаковываем в `.part`
     * и проверяем размер с SHA-256 уже распакованного файла.
     *
     * Докачка здесь не применяется: размер и хеш относятся к распакованному
     * файлу, а склеивать половины gzip-потока дороже, чем скачать 38 МБ заново.
     */
    private fun downloadCompressed(model: ModelFile, onBytes: (Long) -> Unit) {
        val target = verifier.file(model.name)
        val archive = verifier.archivePartFile(model.name)
        val part = verifier.partFile(model.name)
        archive.delete()
        part.delete()
        if (target.isFile) target.delete()

        val connection = open(model.url, 0)
        try {
            connection.inputStream.use { input ->
                archive.outputStream().buffered(BUFFER_SIZE).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var written = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        val estimate = (written.toDouble() * ARCHIVE_ESTIMATE).toLong()
                        onBytes(estimate.coerceIn(0L, model.sizeBytes))
                    }
                }
            }
        } finally {
            connection.disconnect()
        }

        java.util.zip.GZIPInputStream(archive.inputStream().buffered(BUFFER_SIZE)).use { gzip ->
            part.outputStream().buffered(BUFFER_SIZE).use { output ->
                gzip.copyTo(output, BUFFER_SIZE)
            }
        }
        archive.delete()

        val size = part.length()
        if (size != model.sizeBytes) {
            throw LocalizedError(
                R.string.error_unpack_size,
                listOf(model.name, size.toString(), model.sizeBytes.toString()),
            )
        }
        if (!verifier.sha256(part).equals(model.sha256, ignoreCase = true)) {
            part.delete()
            throw LocalizedError(R.string.error_unpack_damaged, listOf(model.name))
        }
        if (!part.renameTo(target)) throw LocalizedError(R.string.error_model_save, listOf(model.name))
        onBytes(model.sizeBytes)
    }

    /** Открывает соединение, разворачивая редирект на CDN вручную. */
    private fun open(url: String, fromByte: Long): HttpURLConnection {
        var current = URL(url)
        repeat(MAX_REDIRECTS) {
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            if (fromByte > 0L) connection.setRequestProperty("Range", "bytes=$fromByte-")

            val code = connection.responseCode
            if (code in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                val target = location ?: throw LocalizedError(R.string.error_redirect_without_target)
                current = URL(current, target)
                return@repeat
            }
            return connection
        }
        throw LocalizedError(R.string.error_too_many_redirects)
    }

    private companion object {
        const val BUFFER_SIZE = 1 shl 16

        /** Во сколько раз распакованный файл больше архива — только для прогресса. */
        const val ARCHIVE_ESTIMATE = 1.15f
        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 60_000
        const val MAX_REDIRECTS = 5
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
