package dev.dubr1k.gigaam.models

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.models.AsrModelSpec
import dev.dubr1k.gigaam.core.models.ModelCatalog
import dev.dubr1k.gigaam.core.models.ModelFile
import dev.dubr1k.gigaam.core.models.ModelVerifier
import dev.dubr1k.gigaam.core.models.exclusiveFiles
import dev.dubr1k.gigaam.core.models.unsharedFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Одна модель в списке выбора. */
data class ModelOption(
    val spec: AsrModelSpec,
    val installed: Boolean,
    val selected: Boolean,
) {
    val megabytes: Int get() = spec.megabytes
}

/** Что именно скачивается: название модели или общие модели спикеров. */
sealed interface DownloadTitle {
    data class Model(val name: String) : DownloadTitle

    data object Speakers : DownloadTitle
}

/** Состояние подготовки весов. */
sealed interface ModelsState {
    data object Checking : ModelsState

    /** Список моделей: выбранная и что уже скачано. */
    data class Ready(
        val options: List<ModelOption>,
        val selectedKey: String,
        /** Скачаны ли модели диаризации (сегментация и эмбеддинги). */
        val diarizationInstalled: Boolean = false,
        /** Включено ли разделение спикеров. */
        val diarizationEnabled: Boolean = false,
        val speakerDownloadError: String? = null,
    ) : ModelsState {
        val selected: ModelOption get() = options.first { it.spec.key == selectedKey }

        /** Можно идти распознавать: выбранная модель на диске. */
        val usable: Boolean get() = selected.installed

        internal fun speakerFailure(message: String): Ready = copy(speakerDownloadError = message)
    }

    data class Downloading(
        val title: DownloadTitle,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : ModelsState {
        val progress: Float
            get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
    }

    data class Failed(val message: String) : ModelsState
}

/**
 * Выбор модели и загрузка весов.
 *
 * Модели независимы: можно держать на диске несколько и переключаться без
 * повторной загрузки. Проверка идёт по выбранной модели, потому что 1,2 ГБ
 * multilingual v2 никто не хочет качать случайно.
 *
 * Все операции — проверка, выбор, докачка, удаление — идут строго по одной:
 * иначе докачка пишет в те же файлы, которые удаление уже снесло, а поздняя
 * проверка публикует «модель на месте» уже после удаления. Поэтому каждая
 * операция берёт [operations], и только внутри неё считается и публикуется
 * состояние.
 */
class ModelsViewModel(
    private var verifier: ModelVerifier,
    private var downloader: ModelDownloader,
    private val preferences: AsrModelPreferences,
    private val diarization: DiarizationPreferences? = null,
    /** Поток для диска: в тестах подменяется, в приложении — общий IO. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Освободить веса, которые рантайм держит открытыми. Вызывается на [io]
     * непосредственно перед удалением файлов: на Windows и в ONNX Runtime
     * отображённый файл иначе не снять с диска.
     */
    private val releaseWeights: () -> Unit = {},
    /**
     * Текст ошибки для пользователя. В приложении подставляется строка ресурса
     * на языке устройства, в тестах — сообщение исключения как есть.
     */
    private val errorText: (Throwable, Int) -> String = { error, _ -> error.message.orEmpty() },
    private val storage: ModelStorage? = null,
) : ViewModel() {

    private val _state = MutableStateFlow<ModelsState>(ModelsState.Checking)
    val state: StateFlow<ModelsState> = _state.asStateFlow()

    private val operations = Mutex()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            operations.withLock {
                _state.value = ModelsState.Checking
                _state.value = withContext(io) { inspect() }
            }
        }
    }

    fun changeDirectory(directory: java.io.File) {
        val locations = storage ?: return
        if (_state.value is ModelsState.Downloading || operations.isLocked) return
        viewModelScope.launch {
            operations.withLock {
                _state.value = ModelsState.Checking
                _state.value = try {
                    withContext(io) {
                        releaseWeights()
                        locations.select(directory)
                        verifier = ModelVerifier(locations.selected())
                        downloader = ModelDownloader(verifier)
                        inspect()
                    }
                } catch (error: Exception) {
                    rethrowCancellation(error)
                    ModelsState.Failed(errorText(error, R.string.model_unavailable))
                }
            }
        }
    }

    fun select(key: String) {
        viewModelScope.launch {
            operations.withLock {
                val spec = ModelCatalog.byKey(key)
                _state.value = ModelsState.Checking
                _state.value = withContext(io) {
                    preferences.key = spec.key
                    inspect()
                }
            }
        }
    }

    /** Включить или выключить разделение спикеров (только если модели на диске). */
    fun setDiarization(enabled: Boolean) {
        viewModelScope.launch {
            operations.withLock {
                _state.value = withContext(io) {
                    if (!enabled || verifier.isReady(ModelCatalog.diarizationFiles)) {
                        diarization?.enabled = enabled
                    }
                    inspect()
                }
            }
        }
    }

    /** Скачать модели диаризации: они общие для всех распознающих моделей. */
    fun downloadDiarization(enableByDefault: Boolean = true) {
        viewModelScope.launch {
            operations.withLock {
                // Optional speaker weights must not invalidate an installed ASR model.
                val previous = _state.value as? ModelsState.Ready
                val total = ModelCatalog.totalSize(ModelCatalog.diarizationFiles)
                _state.value = ModelsState.Downloading(DownloadTitle.Speakers, 0, total)
                try {
                    withContext(io) {
                        downloader.download(ModelCatalog.diarizationFiles) { downloaded, all ->
                            _state.value = ModelsState.Downloading(DownloadTitle.Speakers, downloaded, all)
                        }
                    }
                    _state.value = withContext(io) {
                        if (enableByDefault) diarization?.enabled = true
                        inspect()
                    }
                } catch (error: Exception) {
                    rethrowCancellation(error)
                    val message = errorText(error, R.string.error_download_diarization)
                    _state.value = if (!enableByDefault && previous != null) previous.speakerFailure(message)
                        else ModelsState.Failed(message)
                }
            }
        }
    }

    /** Скачать файлы выбранной модели. */
    fun download() {
        viewModelScope.launch {
            operations.withLock {
                val spec = preferences.spec()
                _state.value = ModelsState.Downloading(
                    DownloadTitle.Model(spec.title),
                    0,
                    ModelCatalog.totalSize(spec.files),
                )
                try {
                    withContext(io) {
                        downloader.download(spec.files) { downloaded, all ->
                            _state.value = ModelsState.Downloading(DownloadTitle.Model(spec.title), downloaded, all)
                        }
                    }
                    _state.value = withContext(io) { inspect() }
                } catch (error: Exception) {
                    rethrowCancellation(error)
                    _state.value = ModelsState.Failed(errorText(error, R.string.error_download_models))
                }
            }
        }
    }

    /**
     * Удалить веса модели с диска.
     *
     * Сносятся только файлы, которых нет у других моделей, и хвосты загрузки:
     * общий энкодер, VAD, чужие файлы и всё постороннее в каталоге остаётся.
     * Если удалили выбранную модель, выбор переезжает на другую установленную,
     * иначе — на модель по умолчанию или следующую в списке: экран предложит
     * её скачать, и распознавание не запустится на пустом месте.
     *
     * Повторное нажатие безопасно: файлов уже нет, выбор не меняется.
     */
    fun removeModel(key: String) {
        val spec = ModelCatalog.models.firstOrNull { it.key == key } ?: return
        viewModelScope.launch {
            operations.withLock {
                _state.value = ModelsState.Checking
                _state.value = try {
                    withContext(io) {
                        unlink(exclusiveFiles(spec))
                        inspect(removedKey = spec.key)
                    }
                } catch (error: Exception) {
                    rethrowCancellation(error)
                    ModelsState.Failed(errorText(error, R.string.error_remove_weights))
                }
            }
        }
    }

    /**
     * Удалить модели диаризации. Разделение спикеров после этого выключается:
     * без весов оно молча не работает, а флаг в настройках остался бы включён.
     */
    fun removeDiarization() {
        viewModelScope.launch {
            operations.withLock {
                _state.value = ModelsState.Checking
                _state.value = try {
                    withContext(io) {
                        unlink(unsharedFiles(ModelCatalog.diarizationFiles))
                        diarization?.enabled = false
                        inspect()
                    }
                } catch (error: Exception) {
                    rethrowCancellation(error)
                    ModelsState.Failed(errorText(error, R.string.error_remove_diarization))
                }
            }
        }
    }

    /**
     * Освободить веса и снести файлы. Вызывается на [io], внутри [operations]:
     * между освобождением и удалением ничего не должно успеть открыть файл.
     */
    private fun unlink(files: List<ModelFile>) {
        val present = files.filter { verifier.hasAnyFile(it.name) }
        if (present.isEmpty()) return
        releaseWeights()
        present.forEach { verifier.delete(it.name) }
    }

    /** Отмена корутины — не ошибка экрана: её нельзя превращать в [ModelsState.Failed]. */
    private fun rethrowCancellation(error: Exception) {
        if (error is CancellationException) throw error
    }

    private fun inspect(removedKey: String? = null): ModelsState.Ready {
        val stored = preferences.key
        val installed = ModelCatalog.models.filterTo(mutableSetOf()) { verifier.isReady(it.files) }
        val selected = if (stored == removedKey) {
            installed.firstOrNull() ?: ModelCatalog.byKey(stored)
        } else {
            ModelCatalog.byKey(stored)
        }
        if (stored != selected.key) preferences.key = selected.key
        val options = ModelCatalog.models.map { spec ->
            ModelOption(spec, installed = spec in installed, selected = spec == selected)
        }
        return ModelsState.Ready(
            options = options,
            selectedKey = selected.key,
            diarizationInstalled = verifier.isReady(ModelCatalog.diarizationFiles),
            diarizationEnabled = diarization?.enabled == true,
        )
    }
}
