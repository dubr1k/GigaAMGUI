package dev.dubr1k.gigaam.core.asr

/**
 * Жадное CTC-декодирование: argmax по классам на каждый кадр, свёртка
 * подряд идущих одинаковых токенов, удаление blank.
 *
 * Пустой [blankIndex] = -1 означает «в словаре нет blank-класса» и годится
 * только для синтетических проверок правил.
 */
object CtcDecoder {

    fun decode(
        frames: Array<FloatArray>,
        classes: Int,
        blankIndex: Int = -1,
    ): List<Int> {
        require(classes > 0) { "число классов должно быть положительным" }
        val tokens = ArrayList<Int>(frames.size)
        var previous = -1
        for (frame in frames) {
            require(frame.size >= classes) {
                "в кадре ${frame.size} значений, ожидалось не меньше $classes"
            }
            var best = 0
            var bestValue = frame[0]
            for (index in 1 until classes) {
                if (frame[index] > bestValue) {
                    bestValue = frame[index]
                    best = index
                }
            }
            if (best != previous) {
                if (best != blankIndex) tokens.add(best)
                previous = best
            }
        }
        return tokens
    }
}
