package dev.dubr1k.gigaam.core.asr

/**
 * Для v3 RNN-T и Multilingual CTC процессорный ONNX Runtime 1.32 на Mac ARM64
 * дал другие токены при неизменном INT8-графе. Эталоны получены Python-декодером
 * на тех же файлах .f32. Сравнение токенов и текста остаётся строгим.
 */
internal fun int8Reference(path: String): String {
    val mac = System.getProperty("os.name").startsWith("Mac")
    val arm = System.getProperty("os.arch") in setOf("aarch64", "arm64")
    return if (mac && arm) path.replaceFirst("asr/", "asr/macos-arm64/") else path
}
