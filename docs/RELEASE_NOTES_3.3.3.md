# GigaAMGUI 3.3.3 · Android 3.8.3

## Русский

### Одна модель для приложения, терминала и MCP

Если вы уже выбрали модель в Liquid для macOS, после обновления сначала откройте Liquid. Он один раз перенесёт ваш выбор в общие настройки. Перезапустите PyQt и TUI, если они открыты. Локальный `gigaam mcp` в режиме stdio прочитает настройки при следующем запросе. Чтобы разово выбрать другую модель, передайте её имя в `model`.

В TUI 2.2.2 можно выбрать и прежнюю модель разделения голосов `pyannote-3.1`. Для повторного использования скачанных весов оставьте тот же движок и папку моделей. Форматы весов MLX, ONNX и PyTorch различаются.

### Интерфейс

- В Liquid поле «Папка сессий» и кнопка «Выбрать» теперь одной высоты. Длинный путь можно редактировать прямо в поле.
- В PyQt на Linux исправили отображение вкладок, выпадающих списков и числовых полей. Номер v3 остался в названии модели, но не в заголовке приложения.
- В Rust Liquid для Windows и Linux убрали повторяющиеся вкладки настроек. В Live расширили списки источников звука и моделей.
- На узких экранах в веб-панели кнопки в шапке переносятся на следующую строку, а поля настройки субтитров помещаются рядом с подписями.

### Android

В версии 3.8.3 откройте «Настройки» → «Обновления приложения», проверьте наличие новой версии и нажмите «Обновить». Приложение само подберёт APK и проверит его перед установкой. Если Android запросит разрешение на установку из этого источника, выдайте его для GigaAM и вернитесь в приложение. Подтвердите обновление в системном окне.

При переходе со старой версии может понадобиться один раз открыть APK вручную. Если установка не удалась, **не удаляйте приложение**: можно потерять записи. [Как выбрать APK и сохранить данные](android/RELEASE.md).

## English

### Shared model selection

If you previously selected a model in Liquid for macOS, open Liquid first after upgrading. It migrates that choice once. Restart open PyQt and TUI sessions. Local `gigaam mcp` over stdio reads the selection on each request. Pass `model` to override it for one call.

TUI 2.2.2 also supports selecting `pyannote-3.1` for speaker diarization. Keep the same backend and model folder to reuse downloaded weights. MLX, ONNX and PyTorch use different formats.

### Interface

- Liquid aligns the editable Live session folder field with the Choose button.
- PyQt fixes tabs, drop-downs and numeric controls on Linux. The window title no longer identifies the entire app as v3.
- Rust Liquid on Windows and Linux removes duplicate settings tabs and gives the Live audio source and model selectors more space.
- The web panel wraps the header controls and keeps subtitle inputs beside their labels on small screens.

### Android

From 3.8.3, go to Settings → App updates, check for a new version and tap Update. GigaAM selects and checks the APK. If prompted, allow installs from GigaAM, return to the app and confirm the system installer dialog.

Older builds may require opening the APK manually once. **Do not uninstall the app if installation fails**: you could lose recordings. [APK selection and data migration](android/RELEASE.md).
