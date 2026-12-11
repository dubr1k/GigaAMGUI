package dev.dubr1k.gigaam.core.tinyasr

/**
 * Язык распознавания для TinyASR.
 *
 * Модель `en-ru-uk` знает три языка. [AUTO] означает «пусть решает сам»: в этом
 * режиме библиотека перебирает языки модели и выбирает тот, на котором текст
 * получился правдоподобнее — это медленнее, но не требует выбора от человека.
 * Ручной режим быстрее и не путает близкие языки (русский и украинский).
 */
enum class TinyAsrLanguage(
    /** Код для C-API: null — все языки модели. */
    val code: String?,
    /** Название для интерфейса. */
    val title: String,
) {
    AUTO(null, "Авто"),
    RUSSIAN("ru", "Русский"),
    ENGLISH("en", "English"),
    UKRAINIAN("uk", "Українська"),
    ;

    companion object {
        fun fromKey(key: String?): TinyAsrLanguage =
            entries.firstOrNull { it.name == key } ?: AUTO
    }
}
