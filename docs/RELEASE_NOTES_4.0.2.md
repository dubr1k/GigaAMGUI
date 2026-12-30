# GigaAMGUI 4.0.2

[Русский](#русский) · [English](#english)

## Русский

### TinyASR на 75 языках

Обновили движок [Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) до API 10. У модели 37 пакетов и 94 варианта выбора с учётом письменностей и региональных различий.

1. Выберите TinyASR и откройте выбор языка речи. В TUI введите `/asr-language`.
2. Введите название или код. Например, для немецкого подойдут «немецкий», «Deutsch» и `de`.
3. Выберите вариант и запустите распознавание. При первой обработке приложение скачает нужный пакет и проверит его. Языки из одного пакета используют общие файлы.

> «Авто» определяет русский, английский и украинский. Другие языки выбирайте вручную. Перед поездкой без интернета один раз обработайте запись с каждым нужным пакетом. В офлайн-сборку входит базовый пакет.

### GigaAM v4 CTC и прогресс обработки

Для сравнения с RNN-T выберите **GigaAM v4 CTC** (`v4_ctc`). Приложение скачает [экспорт ONNX INT8](https://huggingface.co/guest363/gigaam-v4-e2e-ctc-int8-onnx) и проверит контрольные суммы модели и словаря. Загрузка занимает около 242 МБ. Модель выдаёт таймкоды слов. Полнота расшифровки зависит от записи.

В Android общий процент виден с начала чтения файла. На чтение отведены первые 10% шкалы. Если длительность неизвестна, видно, сколько секунд звука уже прочитано. При переходе к распознаванию и разделению голосов шкала продолжает расти.

### Время ожидания LLM

В настройках LLM API укажите целое число секунд больше нуля ([#89](https://github.com/dubr1k/GigaAMGUI/issues/89)). По умолчанию это 180 секунд. Если локальная модель долго обдумывает ответ, попробуйте 600 секунд. При потоковом ответе отсчёт начинается заново с каждой порцией данных. Настройка относится к OpenAI-совместимым API и Anthropic. В TUI используйте `/llm-timeout 600`, в MCP доступна переменная `LLM_TIMEOUT`.

### Обновление

Режим «Подкаст / интервью» входит в стандартные сборки Liquid и Rust Liquid. Отдельный файл с пометкой podcast больше не нужен. Android можно обновить поверх предыдущей стабильной версии. Сохранённые базовые веса TinyASR подходят для новой версии.

| Клиент | Пример ручного выбора |
|---|---|
| TUI | `/asr-language de` |
| CLI | `--model tinyasr-en-ru-uk --language de` |
| REST и MCP | `language` со значением `de` |

## English

### TinyASR in 75 languages

The [Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) engine now uses API 10. There are 37 packs and 94 choices including regional and writing variants.

1. Select TinyASR and open the speech language picker. In the TUI use `/asr-language`.
2. Search by name or code. For example, try German, Deutsch or `de`.
3. Choose a language and start transcription. The app downloads and verifies the required pack on first use. Languages in the same pack share the download.

> Auto detects Russian, English and Ukrainian. Select other languages manually. Run each required pack once before working offline. Offline builds include the base pack.

### GigaAM v4 CTC and file progress

Choose **GigaAM v4 CTC** (`v4_ctc`) to compare results with RNN-T. The app downloads the [ONNX INT8 export](https://huggingface.co/guest363/gigaam-v4-e2e-ctc-int8-onnx) and verifies the model and vocabulary checksums. The download is about 242 MB. The model provides word timestamps. Transcription accuracy depends on the recording.

On Android the progress bar starts when the app begins reading a file. Decoding accounts for the first 10%. When duration is unknown, the app shows the number of seconds decoded. Progress continues through recognition and speaker separation.

### LLM timeout

Set a positive number of seconds in the LLM API settings ([#89](https://github.com/dubr1k/GigaAMGUI/issues/89)). The default is 180 seconds. Try 600 seconds if your local model takes a long time to respond. For streaming responses the timer resets when data arrives. This setting applies to OpenAI-compatible and Anthropic APIs. Use `/llm-timeout 600` in the TUI or `LLM_TIMEOUT` for MCP.

### Updating

The standard Liquid and Rust Liquid builds now include podcast mode. On Android install the matching APK over the previous stable release. Existing TinyASR base weights can be reused.

| Client | Manual language example |
|---|---|
| TUI | `/asr-language de` |
| CLI | `--model tinyasr-en-ru-uk --language de` |
| REST and MCP | Set `language` to `de` |
