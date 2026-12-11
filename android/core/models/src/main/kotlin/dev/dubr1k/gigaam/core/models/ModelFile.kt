package dev.dubr1k.gigaam.core.models

/**
 * Файл модели: имя на диске, адрес загрузки, размер и SHA-256.
 *
 * Размер и хеш закреплены в коде намеренно: это INT8-экспорты с конкретной
 * ревизией, и «та же модель, но другая» тихо меняет текст распознавания.
 */
data class ModelFile(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    /**
     * Файл лежит по адресу сжатым: размер и хеш относятся к распакованному.
     * Так публикует веса TinyASR — на диске нужен распакованный `.tzf`.
     */
    val gzipped: Boolean = false,
)
