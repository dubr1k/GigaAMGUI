# GigaAMGUI 3.3.3 · Android 3.8.3 · TUI 2.2.2

## Русский

На Android теперь можно скопировать пять минут разговора одним выделением. Если нужны отдельные реплики из разных частей записи, найдите их по словам или имени спикера и скопируйте вместе. На компьютере Liquid для macOS, PyQt, терминал и локальный MCP теперь используют общие настройки распознавания.

### Android: как выбрать отрывок

**Несколько реплик подряд.** Откройте свежую расшифровку или запись из журнала и выберите **⋮ → Без тайм-кодов**. Удерживайте первое слово, растяните выделение до конца отрывка и нажмите «Копировать». В тексте нет меток времени и имён спикеров. Поиск находит фразу, даже если её начало и конец попали в разные реплики.

Плеер остаётся в том же окне. Во время воспроизведения приложение подсвечивает текущее слово или фразу. Нажмите на слово, чтобы услышать его. Если для слова нет точной метки, звук начнётся с начала фрагмента. Чтобы вернуть время и имена спикеров, выберите **⋮ → По фрагментам**. Переключение не меняет исходную стенограмму и экспортируемые файлы.

**Реплики из разных мест.** Откройте **⋮ → Выбрать реплики** и нажмите на лупу. Например, найдите «сроки», отметьте два ответа, затем найдите «бюджет» и добавьте ещё один. При смене запроса выбор сохраняется. Кнопка копирования перенесёт все три ответа в буфер обмена в порядке записи, с именами спикеров, если они есть. Выбранные реплики также можно отправить в заметку или на постобработку.

[Посмотреть сплошной текст](https://github.com/dubr1k/GigaAMGUI/blob/v3.3.3/assets/screenshots/android-continuous.png) · [Посмотреть поиск по репликам](https://github.com/dubr1k/GigaAMGUI/blob/v3.3.3/assets/screenshots/android-reply-picker.png)

### Как обновить Android и сохранить записи

**Установите один APK поверх прежней стабильной версии. Не удаляйте приложение при ошибке установки:** можно потерять записи. Для большинства современных телефонов подходит ARM64. Если не знаете архитектуру, выберите универсальный APK. В старой версии может понадобиться открыть скачанный файл вручную. [Что проверить, если Android отказал в установке](https://github.com/dubr1k/GigaAMGUI/blob/v3.3.3/android/RELEASE.md).

**Начиная с 3.8.3**, для следующего обновления откройте **Настройки → Обновления приложения → Проверить обновления**. Завершите запись или обработку и нажмите «Обновить». Приложение само подберёт и проверит APK. Если Android запросит разрешение на установку, выдайте его для GigaAM и вернитесь в приложение. Подтвердите установку в системном окне.

### Одна модель для приложения, терминала и MCP

Раньше можно было выбрать v4 в Liquid, а в терминале или MCP снова получить предложение скачать v3. Если вы пользуетесь Liquid для macOS, **после обновления сначала откройте Liquid**. При первом запуске он перенесёт выбор модели и движка в общие настройки. Перезапустите PyQt и TUI, если они открыты. Локальный `gigaam mcp` в режиме stdio прочитает настройки при следующем запросе. Параметр `model` меняет модель только для одного вызова.

Чтобы использовать уже скачанные файлы, оставьте тот же движок и папку моделей. Для MLX, ONNX и PyTorch нужны разные файлы. В TUI 2.2.2 также исправили выбор `pyannote-3.1` для разделения голосов: терминал больше не заменяет её на `pyannote-community`.

### Что изменилось в интерфейсе

- **Liquid на macOS.** Поле «Папка сессий» выровняли с кнопкой «Выбрать». Длинный путь можно править прямо в поле.
- **Rust Liquid на Windows и Linux.** Убрали дублирующиеся вкладки настроек. В Live расширили списки источников звука и моделей.
- **PyQt.** Исправили отображение вкладок, списков и числовых полей на Linux. Убрали v3 из заголовка приложения: поколение указано в названии модели.
- **Веб-панель.** На узких экранах кнопки переносятся на следующую строку. Исправили контраст раскрывающихся списков.

## Скачать · Downloads

| Платформа / Platform | Сборка / Package |
|---|---|
| Android 9+ | [ARM64](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAM-3.8.3-arm64-v8a.apk) · [Универсальный / Universal](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAM-3.8.3-universal.apk) |
| Windows x64 | [Rust Liquid](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMGUI-Rust-Liquid-windows-x64-setup.exe) · [PyQt](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMTranscriber-windows-x64.exe) |
| Linux x64 | [Rust Liquid AppImage](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMGUI-Rust-Liquid-linux-x64.AppImage) · [PyQt](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMTranscriber-linux-x64) |
| macOS · Apple Silicon | [Liquid](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMLiquid-macos-arm64-v3.3.3.zip) · [Liquid Offline](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMLiquid-macos-arm64-offline-v3.3.3.zip) · [PyQt](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMTranscriber-macos-app-v3.3.3.zip) |
| macOS · Intel | [PyQt Offline](https://github.com/dubr1k/GigaAMGUI/releases/download/v3.3.3/GigaAMTranscriber-macos-x86_64-app-offline-v3.3.3.zip) |

[Все варианты установки и снимки интерфейса](https://github.com/dubr1k/GigaAMGUI/blob/v3.3.3/README.md) · [Installation guide and screenshots](https://github.com/dubr1k/GigaAMGUI/blob/v3.3.3/README_EN.md)

## English

### Android 3.8.3: copy a passage or collect individual replies

For a continuous passage, open a new or saved transcript and choose **⋮ → Without timestamps**. Long-press the first word, extend the selection across replies and tap **Copy**. Search now finds phrases that span reply boundaries. Playback highlighting and tap-to-seek still work in the same window. If word timing is unavailable, playback starts at the beginning of the segment. Choose **⋮ → By segment** to restore timestamps and speaker names. Switching views does not change the saved transcript or exports.

For replies from different parts of a recording, choose **⋮ → Select replies** and tap the search icon. Search by text or speaker name. Changing the query keeps earlier selections. Copy the selected replies in recording order with speaker names, add them to a note or send them for post-processing.

### Updating Android without losing recordings

Install **one APK over the previous stable version**. Use ARM64 for most modern phones or Universal if unsure. Older versions may require opening the downloaded APK manually. **Do not uninstall the app if the update fails:** you could lose recordings.

For future updates from 3.8.3 onward, open **Settings → App updates → Check for updates**. Finish any recording or transcription, then tap **Update**. GigaAM selects and verifies the APK. If prompted, allow installs from GigaAM, return to the app and confirm the Android installation dialog.

### Shared recognition settings

If you previously selected a model in Liquid for macOS, **open Liquid first after upgrading**. It transfers your model and backend choice to the shared settings once. Restart open PyQt and TUI sessions. Local `gigaam mcp` over stdio reads the settings on the next request. Pass `model` to override the choice for one call.

Keep the same backend and model directory to reuse existing downloads. MLX, ONNX and PyTorch require different files. TUI 2.2.2 now keeps an explicit `pyannote-3.1` selection instead of switching to `pyannote-community`.

### Desktop and web

Liquid for macOS aligns the editable session folder field with the Choose button. Rust Liquid for Windows and Linux removes duplicate settings tabs and widens the Live selectors. PyQt fixes tabs, drop-downs and numeric controls on Linux and drops the misleading v3 from the app title. The web panel improves drop-down contrast and wraps controls on narrow screens.
