package dev.dubr1k.gigaam.core.models

/** Как модель декодирует выход: CTC-свёртка, RNN-T или собственный рантайм TinyASR. */
enum class AsrModelKind { CTC, RNNT, TINY_ASR }

/**
 * Одна распознающая модель: файлы, способ декодирования и подпись для выбора.
 *
 * Спецификация не знает про сеть и диск — это просто описание, какие файлы
 * нужны. Загрузкой занимается ModelDownloader, проверкой — ModelVerifier.
 */
data class AsrModelSpec(
    val key: String,
    val title: String,
    val note: String,
    val kind: AsrModelKind,
    /** CTC-модель, энкодер RNN-T или веса TinyASR. */
    val primary: ModelFile,
    /** Словарь: у CTC и RNN-T обязателен, у TinyASR словарь внутри модели. */
    val vocabulary: ModelFile? = null,
    /**
     * Шаг RNN-T: у CTC его нет. У v4 и multilingual v2 предиктор и joint слиты
     * в один граф, поэтому им хватает одного файла; у раздельного RNN-T вместо
     * него лежат отдельные [decoder] и [joint].
     */
    val advance: ModelFile? = null,
    /** Предиктор раздельного RNN-T: эмбеддинг и LSTM по предыдущим токенам. */
    val decoder: ModelFile? = null,
    /** Joint-сеть раздельного RNN-T: смешивает выход энкодера и предиктора. */
    val joint: ModelFile? = null,
    /** Дополнительный файл: у TinyASR это Silero VAD. */
    val extra: ModelFile? = null,
    /** Размер one-hot вектора языка: 0 — модель его не требует. */
    val languageSlots: Int = 0,
) {
    val files: List<ModelFile> = listOfNotNull(primary, advance, decoder, joint, vocabulary, extra)

    /** Энкодер, предиктор и joint лежат тремя весами — так устроен v3 e2e RNN-T. */
    val splitRnnt: Boolean get() = joint != null

    /** Сколько занимает на диске, в мегабайтах (десятичных, как в интерфейсе). */
    val megabytes: Int = (files.sumOf { it.sizeBytes } / 1_000_000).toInt()

    val kindLabel: String
        get() = when (kind) {
            AsrModelKind.CTC -> "CTC"
            AsrModelKind.RNNT -> "RNN-T"
            AsrModelKind.TINY_ASR -> "INT4"
        }
}
