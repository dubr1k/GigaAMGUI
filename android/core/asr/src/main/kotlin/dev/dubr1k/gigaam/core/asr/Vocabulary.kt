package dev.dubr1k.gigaam.core.asr

/**
 * Словарь модели: файл вида `токен индекс`, по строке на токен.
 *
 * Пробел в тексте кодируется символом `▁` (U+2581), blank-токен — последним
 * элементом словаря. Разбор намеренно строгий: индекс должен совпадать с
 * порядком строки, иначе текст поедет молча.
 */
class Vocabulary(
    val tokens: List<String>,
    val blankIndex: Int = tokens.lastIndex,
) {
    init {
        require(tokens.isNotEmpty()) { "словарь пуст" }
        require(blankIndex in tokens.indices) { "blank-токен вне словаря" }
    }

    val size: Int get() = tokens.size

    /** Текст из последовательности индексов без blank-токенов. */
    fun decode(indices: List<Int>): String = buildString {
        for (index in indices) {
            if (index == blankIndex) continue
            append(tokens.getOrElse(index) { "" })
        }
    }.replace(WORD_SEPARATOR, " ").trim()

    companion object {
        const val WORD_SEPARATOR = "▁"

        fun parse(content: String): Vocabulary {
            val tokens = content.lineSequence()
                .filter { it.isNotBlank() }
                .map { line ->
                    val separator = line.lastIndexOf(' ')
                    require(separator > 0) { "строка словаря без индекса: '$line'" }
                    line.substring(0, separator) to line.substring(separator + 1).toInt()
                }
                .toList()

            tokens.forEachIndexed { position, (_, index) ->
                require(index == position) {
                    "словарь нарушен: строка $position объявляет индекс $index"
                }
            }
            return Vocabulary(tokens.map { it.first })
        }
    }
}
