package dev.dubr1k.gigaam.core.media

/**
 * Исключение разбора медиафайла: битый заголовок, неподдерживаемый кодек или
 * оборванные данные. Текст пригоден для показа пользователю.
 */
class MediaFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
