package dev.dubr1k.gigaam.core.asr

/**
 * Перенос временных меток слов при ручной правке текста фрагмента.
 *
 * Правила:
 * - При переименовании спикера метки не меняются.
 * - При замене текста переносятся ТОЛЬКО однозначно сопоставленные слова с
 *   пересчётом их UTF-16 диапазонов в новом тексте.
 * - Для вставок и неоднозначных повторов в изменённом участке метка слова не
 *   подставляется: клик по такому слову переходит к началу фрагмента.
 * - Сброс правки до сохранения возвращает исходный список слов.
 */
object WordEditMapper {

    private data class TokenSpan(
        val raw: String,
        val normalized: String,
        val fromUtf16: Int,
        val toUtf16: Int,
    )

    fun preserveTimingsOnEdit(
        oldText: String,
        newText: String,
        oldWords: List<TimedWord>,
    ): List<TimedWord> {
        if (oldWords.isEmpty() || newText.isBlank()) return emptyList()
        if (newText == oldText) return oldWords

        val oldTokens = oldWords.mapNotNull { w ->
            if (w.fromUtf16 !in 0 until w.toUtf16 || w.toUtf16 > oldText.length) return@mapNotNull null
            val raw = oldText.substring(w.fromUtf16, w.toUtf16)
            val norm = normalizeWord(raw)
            if (norm.isEmpty()) return@mapNotNull null
            TokenSpan(raw, norm, w.fromUtf16, w.toUtf16) to w
        }
        if (oldTokens.isEmpty()) return emptyList()

        val newTokens = extractWordSpans(newText)
        if (newTokens.isEmpty()) return emptyList()

        // 1. Находим однозначные якоря: пары совпадающего префикса, совпадающего
        //    суффикса и слов, встречающихся ровно по одному разу в обеих строках
        //    в строго возрастающем порядке (patience-подобное выравнивание).
        val oldCount = oldTokens.size
        val newCount = newTokens.size
        val mapping = IntArray(newCount) { -1 } // newIdx -> oldIdx

        val totalOldFreq = HashMap<String, Int>()
        for (item in oldTokens) {
            val k = item.first.normalized
            totalOldFreq[k] = (totalOldFreq[k] ?: 0) + 1
        }
        val totalNewFreq = HashMap<String, Int>()
        for (item in newTokens) {
            val k = item.normalized
            totalNewFreq[k] = (totalNewFreq[k] ?: 0) + 1
        }

        // Префикс и суффикс переносим только пока слово не потеряло однозначность
        // (число вхождений совпадает в старом и новом тексте).
        var prefix = 0
        while (prefix < oldCount && prefix < newCount) {
            val norm = oldTokens[prefix].first.normalized
            if (norm != newTokens[prefix].normalized || totalOldFreq[norm] != totalNewFreq[norm]) break
            mapping[prefix] = prefix
            prefix++
        }

        var suffix = 0
        while (prefix + suffix < oldCount && prefix + suffix < newCount) {
            val norm = oldTokens[oldCount - 1 - suffix].first.normalized
            if (norm != newTokens[newCount - 1 - suffix].normalized || totalOldFreq[norm] != totalNewFreq[norm]) break
            mapping[newCount - 1 - suffix] = oldCount - 1 - suffix
            suffix++
        }

        val midOldStart = prefix
        val midOldEnd = oldCount - suffix
        val midNewStart = prefix
        val midNewEnd = newCount - suffix

        if (midOldStart < midOldEnd && midNewStart < midNewEnd) {
            alignUniqueAnchors(
                oldTokens = oldTokens,
                newTokens = newTokens,
                oldStart = midOldStart,
                oldEnd = midOldEnd,
                newStart = midNewStart,
                newEnd = midNewEnd,
                mapping = mapping,
            )
        }

        val transferred = ArrayList<TimedWord>()
        var prevEndMs = -1L
        for (ni in newTokens.indices) {
            val oi = mapping[ni]
            if (oi < 0) continue
            val orig = oldTokens[oi].second
            if (orig.startMs < prevEndMs || orig.endMs <= orig.startMs) continue
            val span = newTokens[ni]
            transferred.add(
                orig.copy(
                    fromUtf16 = span.fromUtf16,
                    toUtf16 = span.toUtf16,
                ),
            )
            prevEndMs = orig.endMs
        }
        return transferred
    }

    private fun alignUniqueAnchors(
        oldTokens: List<Pair<TokenSpan, TimedWord>>,
        newTokens: List<TokenSpan>,
        oldStart: Int,
        oldEnd: Int,
        newStart: Int,
        newEnd: Int,
        mapping: IntArray,
    ) {
        val oldFreq = HashMap<String, Int>()
        val oldPos = HashMap<String, Int>()
        for (i in oldStart until oldEnd) {
            val k = oldTokens[i].first.normalized
            oldFreq[k] = (oldFreq[k] ?: 0) + 1
            oldPos[k] = i
        }
        val newFreq = HashMap<String, Int>()
        for (j in newStart until newEnd) {
            val k = newTokens[j].normalized
            newFreq[k] = (newFreq[k] ?: 0) + 1
        }

        // Кандидаты-якоря: нормализованное слово встречается ровно 1 раз в каждом подотрезке.
        val candidates = ArrayList<Pair<Int, Int>>() // (newIdx, oldIdx)
        for (j in newStart until newEnd) {
            val k = newTokens[j].normalized
            if (oldFreq[k] == 1 && newFreq[k] == 1) {
                candidates.add(j to oldPos.getValue(k))
            }
        }
        if (candidates.isEmpty()) return

        // Берём наибольшую возрастающую подпоследовательность по oldIdx (строго монотонные якоря).
        val lis = longestIncreasingBySecond(candidates)
        var prevOld = oldStart
        var prevNew = newStart
        for ((nj, oi) in lis) {
            mapping[nj] = oi
            // Внутри промежутка между якорями переносим совпадения, только если оба
            // промежутка совпадают слово-в-слово по длине и содержанию.
            matchExactGap(oldTokens, newTokens, prevOld, oi, prevNew, nj, mapping)
            prevOld = oi + 1
            prevNew = nj + 1
        }
        matchExactGap(oldTokens, newTokens, prevOld, oldEnd, prevNew, newEnd, mapping)
    }

    private fun matchExactGap(
        oldTokens: List<Pair<TokenSpan, TimedWord>>,
        newTokens: List<TokenSpan>,
        oldStart: Int,
        oldEnd: Int,
        newStart: Int,
        newEnd: Int,
        mapping: IntArray,
    ) {
        val len = oldEnd - oldStart
        if (len <= 0 || len != newEnd - newStart) return
        for (k in 0 until len) {
            if (oldTokens[oldStart + k].first.normalized != newTokens[newStart + k].normalized) {
                return
            }
        }
        for (k in 0 until len) {
            mapping[newStart + k] = oldStart + k
        }
    }

    private fun longestIncreasingBySecond(pairs: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val n = pairs.size
        val dp = IntArray(n) { 1 }
        val prev = IntArray(n) { -1 }
        var bestIdx = 0
        for (i in 0 until n) {
            for (j in 0 until i) {
                if (pairs[j].second < pairs[i].second && dp[j] + 1 > dp[i]) {
                    dp[i] = dp[j] + 1
                    prev[i] = j
                }
            }
            if (dp[i] > dp[bestIdx]) bestIdx = i
        }
        val out = ArrayList<Pair<Int, Int>>()
        var cur = bestIdx
        while (cur >= 0) {
            out.add(pairs[cur])
            cur = prev[cur]
        }
        return out.asReversed()
    }

    private fun extractWordSpans(text: String): List<TokenSpan> {
        val out = ArrayList<TokenSpan>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && text[i].isWhitespace()) i++
            if (i >= n) break
            val start = i
            while (i < n && !text[i].isWhitespace()) i++
            val raw = text.substring(start, i)
            val norm = normalizeWord(raw)
            if (norm.isNotEmpty()) {
                out.add(TokenSpan(raw, norm, start, i))
            }
        }
        return out
    }

    private fun normalizeWord(raw: String): String =
        raw.lowercase().filter { it.isLetterOrDigit() }.replace('ё', 'е')
}
