package dev.dubr1k.gigaam.core.asr

/** Один декодированный CTC-токен и включительный диапазон его кадров ``[startFrame, endFrame]``. */
data class DecodedCtcToken(
    val token: Int,
    val startFrame: Int,
    val endFrame: Int,
)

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
    ): List<Int> = decodeWithFrames(frames, classes, blankIndex).map { it.token }

    /**
     * То же жадное CTC-декодирование, но с сохранением первого и последнего
     * кадра каждой серии одинаковых токенов. Повтор после blank начинает новую
     * серию.
     */
    fun decodeWithFrames(
        frames: Array<FloatArray>,
        classes: Int,
        blankIndex: Int = -1,
    ): List<DecodedCtcToken> {
        require(classes > 0) { "число классов должно быть положительным" }
        val result = ArrayList<DecodedCtcToken>(frames.size)
        var previous = -1
        for (frameIndex in frames.indices) {
            val frame = frames[frameIndex]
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
            if (best == previous) {
                if (best != blankIndex && result.isNotEmpty()) {
                    val last = result[result.lastIndex]
                    result[result.lastIndex] = last.copy(endFrame = frameIndex)
                }
            } else {
                if (best != blankIndex) {
                    result.add(DecodedCtcToken(token = best, startFrame = frameIndex, endFrame = frameIndex))
                }
                previous = best
            }
        }
        return result
    }
}
