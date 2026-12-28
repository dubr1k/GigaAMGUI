package dev.dubr1k.gigaam.core.diarization

/**
 * Агломеративная кластеризация эмбеддингов с ограничением cannot-link.
 *
 * Два локальных спикера из одного окна не могут оказаться одним человеком —
 * это запрет, а не подсказка. Порог 0,6 подобран под wespeaker-resnet34:
 * медиана попарных расстояний на двухголосом интервью около 0,35, и меньшее
 * значение режет одного спикера на несколько кластеров.
 *
 * Если число спикеров задано явно, оно выполняется всегда, даже когда
 * cannot-link заводит слияния в тупик: пожелание пользователя важнее
 * эвристики.
 */
class SpeakerClusterer(
    private val threshold: Float = DEFAULT_THRESHOLD,
    private val numSpeakers: Int? = null,
) {

    /** Метки по строкам эмбеддингов: номер спикера или −1 для невалидных строк. */
    fun cluster(result: EmbeddingResult, checkpoint: () -> Unit = {}): IntArray {
        val labels = IntArray(result.valid.size) { -1 }
        val validRows = result.valid.indices.filter { result.valid[it] }
        if (validRows.isEmpty()) return labels

        val count = validRows.size
        val target = numSpeakers?.let { it.coerceIn(1, count) }

        val sums = Array(count) { index -> result.embeddings[validRows[index]].copyOf() }
        val centroids = Array(count) { index -> unit(sums[index]) }
        val windows = IntArray(count) { result.windowIndices[validRows[it]] }

        val masks = Array(count) { java.util.BitSet().apply { set(windows[it]) } }
        val members = Array(count) { mutableListOf(it) }
        val active = BooleanArray(count) { true }

        // Для выбора пары достаточно минимума каждой строки. Не храним матрицу
        // N×N (для 90 минут и трёх голосов это ещё около 40 МБ поверх сегментации).
        val nearest = IntArray(count) { -1 }
        val nearestDistance = FloatArray(count) { Float.POSITIVE_INFINITY }

        fun distance(row: Int, other: Int): Float =
            if (masks[row].intersects(masks[other])) Float.POSITIVE_INFINITY
            else cosineDistance(centroids[row], centroids[other])

        fun refresh(row: Int) {
            var best = Float.POSITIVE_INFINITY
            var index = -1
            for (other in 0 until count) {
                if (!active[other] || other == row) continue
                val candidate = distance(row, other)
                if (candidate < best) {
                    best = candidate
                    index = other
                }
            }
            nearest[row] = index
            nearestDistance[row] = best
        }

        for (row in 0 until count) {
            checkpoint()
            refresh(row)
        }

        var remaining = count
        while (remaining > 1) {
            checkpoint()
            if (target != null && remaining <= target) break

            var left = -1
            var best = Float.POSITIVE_INFINITY
            for (row in 0 until count) {
                if (!active[row]) continue
                if (nearestDistance[row] < best) {
                    best = nearestDistance[row]
                    left = row
                }
            }

            val right: Int
            if (best.isFinite()) {
                if (target == null && best > threshold) break
                right = nearest[left]
            } else {
                if (target == null) break
                val forced = closestActivePair(centroids, active) ?: break
                left = forced.first
                right = forced.second
            }

            for (dimension in sums[left].indices) sums[left][dimension] += sums[right][dimension]
            val merged = unit(sums[left])
            centroids[left] = merged
            masks[left].or(masks[right])
            members[left].addAll(members[right])
            members[right].clear()
            active[right] = false
            remaining--

            // Изменился только центр left, а right больше нет. Пересчитываем
            // строку целиком, только когда прежний минимум мог ухудшиться.
            refresh(left)
            for (row in 0 until count) {
                if (!active[row] || row == left) continue
                val candidate = distance(row, left)
                val old = nearest[row]
                if (candidate < nearestDistance[row]) {
                    nearest[row] = left
                    nearestDistance[row] = candidate
                } else if (old == left || old == right) {
                    if (candidate == nearestDistance[row] && left <= old) nearest[row] = left
                    else refresh(row)
                }
            }
        }

        val clusters = (0 until count).filter { active[it] }.sortedBy { members[it].min() }
        clusters.forEachIndexed { label, cluster ->
            for (row in members[cluster]) labels[validRows[row]] = label
        }
        return labels
    }

    private fun closestActivePair(centroids: Array<FloatArray>, active: BooleanArray): Pair<Int, Int>? {
        var best = Float.POSITIVE_INFINITY
        var pair: Pair<Int, Int>? = null
        for (left in centroids.indices) {
            if (!active[left]) continue
            for (right in left + 1 until centroids.size) {
                if (!active[right]) continue
                val distance = cosineDistance(centroids[left], centroids[right])
                if (distance < best) {
                    best = distance
                    pair = left to right
                }
            }
        }
        return pair
    }

    private fun unit(vector: FloatArray): FloatArray {
        var norm = 0.0
        for (value in vector) norm += value.toDouble() * value
        val length = kotlin.math.sqrt(norm).coerceAtLeast(1e-12)
        return FloatArray(vector.size) { (vector[it] / length).toFloat() }
    }

    private fun cosineDistance(left: FloatArray, right: FloatArray): Float {
        var dot = 0.0
        for (index in left.indices) dot += left[index].toDouble() * right[index]
        return (1.0 - dot).toFloat()
    }

    companion object {
        const val DEFAULT_THRESHOLD = 0.6f
    }
}
