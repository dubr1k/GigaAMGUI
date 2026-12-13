package dev.dubr1k.gigaam.models

import android.content.Context
import dev.dubr1k.gigaam.core.models.AsrModelSpec
import dev.dubr1k.gigaam.core.models.ModelCatalog
import java.io.File

/**
 * Где лежат веса выбранной модели.
 *
 * Имена файлов повторяют экспорты Hugging Face: у CTC это одна модель и
 * словарь, у RNN-T — энкодер и словарь плюс либо слитый шаг `advance` (v4 и
 * multilingual v2), либо отдельные предиктор и joint (v3 e2e). VAD общий для
 * всех моделей и необязателен: без него окна режутся по 20 секунд.
 */
class ModelStore(
    private val root: File,
    val spec: AsrModelSpec = ModelCatalog.default,
) {

    fun file(name: String): File = File(root, name)

    /** CTC-модель или энкодер RNN-T. */
    val primary: File get() = file(spec.primary.name)

    /** Словарь есть у CTC и RNN-T; у TinyASR он внутри модели. */
    val vocabulary: File? get() = spec.vocabulary?.let { file(it.name) }

    /** Дополнительный файл: у TinyASR это Silero VAD. */
    val extra: File? get() = spec.extra?.let { file(it.name) }

    /** Шаг RNN-T; у CTC его нет. */
    val advance: File? get() = spec.advance?.let { file(it.name) }

    /** Предиктор раздельного RNN-T; у v4 и multilingual v2 его заменяет [advance]. */
    val decoder: File? get() = spec.decoder?.let { file(it.name) }

    /** Joint-сеть раздельного RNN-T. */
    val joint: File? get() = spec.joint?.let { file(it.name) }

    val vadModel: File get() = file(ModelCatalog.vadModel.name)

    /** Чего не хватает для запуска этой модели. Пустой список — всё на месте. */
    fun missing(): List<File> = spec.files.map { file(it.name) }.filterNot { it.isFile }

    fun isReady(): Boolean = missing().isEmpty()

    fun ensureDirectory(): File {
        if (!root.exists()) root.mkdirs()
        return root
    }

    companion object {
        const val VAD_MODEL_FILE = "silero_vad_16k_op15.onnx"
    }
}

/** Какая модель выбрана пользователем. Ключ, а не индекс: список может расти. */
class AsrModelPreferences(context: Context) {

    private val preferences =
        context.applicationContext.getSharedPreferences("asr_model", Context.MODE_PRIVATE)

    var key: String
        get() = preferences.getString(KEY, ModelCatalog.default.key) ?: ModelCatalog.default.key
        set(value) {
            preferences.edit().putString(KEY, value).apply()
        }

    var audioMode: Int
        get() = preferences.getInt("audio_mode", -1).takeIf { it in -1..MAX_TRACK } ?: -1
        set(value) {
            require(value in -1..MAX_TRACK)
            preferences.edit().putInt("audio_mode", value).apply()
        }

    fun spec(): AsrModelSpec = ModelCatalog.byKey(key)

    /**
     * Язык TinyASR: «Авто» (перебор языков модели) или конкретный.
     *
     * Хранится отдельно от ключа модели: человек может вернуться к GigaAM и
     * обратно, не теряя выбранный язык.
     */
    var tinyLanguage: dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage
        get() = dev.dubr1k.gigaam.core.tinyasr.TinyAsrLanguage.fromKey(
            preferences.getString(KEY_TINY_LANGUAGE, null),
        )
        set(value) {
            preferences.edit().putString(KEY_TINY_LANGUAGE, value.name).apply()
        }

    companion object {
        const val MAX_TRACK = 16
        private const val KEY = "selected"
        private const val KEY_TINY_LANGUAGE = "tiny_language"
    }
}
