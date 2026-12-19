# GigaAMGUI 3.3.1 · Android 3.8.1

[Русский](#русский) · [English](#english)

## Русский

**Теперь можно сверять текст с записью прямо в редакторе.** Например, если в интервью неразборчиво звучит фамилия, поставьте курсор на неё, прослушайте фразу и исправьте текст. Закрывать редактор или сохранять черновик перед прослушиванием не нужно.

### Как прослушать нужное место

В режиме чтения нажмите на слово. В редакторе нажатие только ставит курсор, а звук запускается отдельно. Если у слова нет надёжной временной метки, воспроизведение начнётся с начала реплики. Для прослушивания нужен доступ к исходной записи.

| Приложение | Управление |
|---|---|
| GigaAM Liquid на Mac | Откройте «Результат» и нажмите карандаш. **⌘↩** запускает звук с курсора, **⇧⌘↩** ставит на паузу или продолжает, **⌘S** сохраняет копию в TXT. |
| PyQt | В режиме правки нажмите **F5**, чтобы услышать фразу с позиции курсора, и **F6** для паузы. |
| Rust Liquid на Windows и Linux | В редакторе запустите звук с курсора. Для файлов по ссылке заранее включите «Оставить звук до закрытия результата». |
| Android | Нажмите карандаш, коснитесь слова и запустите воспроизведение. Кнопка «Сохранить» обновит расшифровку в журнале. |
| Терминал (TUI) | Откройте результат клавишей **Enter**. Выберите слово стрелками, нажмите **Enter** для прослушивания, **пробел** для паузы и **Esc** для выхода. |

### Android 3.8.1

- **Live.** Включите «Расшифровывать во время записи» до запуска микрофона. Текст появится, пока вы говорите. Черновик может меняться по мере распознавания. Если модель ещё не скачана, диктофон по-прежнему работает.
- **Чтение.** Уменьшили шапку, чтобы на экране помещалось больше текста. Размер шрифта для стенограммы и Live можно менять без влияния на экспорт. После ручной прокрутки нажмите «К воспроизведению», чтобы вернуться к текущей фразе.
- **Повторное открытие.** Если Android потерял доступ к записи, нажмите «Выбрать исходник» и укажите тот же файл. Текст можно читать и экспортировать без звука.

### Модели и приложения

- Liquid, PyQt и TUI могут использовать общую папку моделей. Выберите её до загрузки, чтобы не скачивать одни и те же веса повторно. Смена папки не переносит файлы. На Android накопитель выбирается в разделе «Модели → Папка».
- На Apple Silicon для GigaAM Multilingual v2 RNN-T появился движок MLX. Исправили обработку длинных записей в Core ML. При включённом VAD движки ONNX и MLX распознают фразы после паузы от 1,5 секунды отдельно, что помогает при смене языка.
- В Liquid кнопки подсвечиваются при наведении. В Rust Liquid журнал под индикатором прогресса показывает, загружается ли модель из сети, идёт ли проверка файлов или уже началось распознавание.
- В приложениях появились сведения об авторах и лицензиях моделей, включая TinyASR. В терминале выполните `gigaam --licenses`.

### Как обновиться

| Система | Какой файл выбрать в разделе Assets |
|---|---|
| Mac с Apple Silicon | `GigaAMLiquid-macos-arm64-v3.3.1.zip` для нативного интерфейса или `GigaAMTranscriber-macos-app-v3.3.1.zip` для PyQt. |
| Mac с Intel | `GigaAMTranscriber-macos-x86_64-app-offline-v3.3.1.zip` (macOS 13 и новее). |
| Windows x64 | Установщик `GigaAMGUI-Rust-Liquid-windows-x64-setup.exe` или портативный `GigaAMTranscriber-windows-x64.exe`. |
| Linux x64 | `GigaAMGUI-Rust-Liquid-linux-x64.AppImage` или `GigaAMTranscriber-linux-x64` для PyQt. |

Если в вашей версии ещё нет проверки обновлений, установите этот выпуск вручную. **Для перехода с Android 3.8.0** установите APK поверх приложения. Большинству телефонов подходит `GigaAM-3.8.1-arm64-v8a.apk`. Если не знаете архитектуру, выберите `GigaAM-3.8.1-universal.apk`. Установку подтверждает Android.

**Если у вас Android Preview**, сначала экспортируйте записи и расшифровки. Стабильное приложение устанавливается отдельно и не видит журнал Preview.

В дальнейшем откройте «Настройки → Обновления» в Liquid, «Справка → Проверить обновления…» в PyQt или раздел обновлений в настройках Rust Liquid и Android. Клиенты проверяют подпись каталога выпусков. Установка настольной версии ждёт завершения активных задач и не обновляет веса моделей.

В терминале `gigaam --check-update` проверяет версию, `gigaam --update` устанавливает обновление. В веб-панели доступен раздел «Обновления и модели». Сервер обновляет администратор с хоста Docker Compose.

Сборки с TinyASR распространяются по GPLv3. В выпуск входят исходники приложения и библиотек, а также архив FFmpeg для Android.

[Выбор APK](https://github.com/dubr1k/GigaAMGUI/blob/main/android/RELEASE.md) · [Настройка обновлений](https://github.com/dubr1k/GigaAMGUI/blob/main/docs/UPDATES.md) · [Условия распространения](https://github.com/dubr1k/GigaAMGUI/blob/main/licenses/TinyASR-distribution.md)

## English

**You can now check the recording without leaving the transcript editor.** If a surname is hard to make out in an interview, place the cursor on it, play the passage and correct the spelling. There’s no need to save a draft first.

### Play a passage

In reading mode, click or tap a word to hear it. In the editor, a click or tap moves the cursor without starting playback. If a word has no reliable timestamp, playback starts at the beginning of the segment. Keep the original recording available.

| App | Controls |
|---|---|
| GigaAM Liquid on Mac | Open Results and click the pencil. **⌘↩** plays from the cursor, **⇧⌘↩** pauses or resumes, and **⌘S** saves a separate TXT file. |
| PyQt | In edit mode, press **F5** to play from the cursor and **F6** to pause. |
| Rust Liquid on Windows and Linux | Play from the cursor in the editor. For URL imports, enable **Keep audio until the result is closed** before processing. |
| Android | Tap the pencil, tap a word and start playback. **Save** updates the transcript in your history. |
| Terminal (TUI) | Press **Enter** to open a result. Select a word with the arrow keys, press **Enter** to play, **Space** to pause and **Esc** to close the viewer. |

### Android 3.8.1

- **Live transcription.** Enable transcription before starting the microphone. Text appears as you speak and may change as more audio comes in. You can still record without downloading a model.
- **Reading.** A smaller header leaves more room for the transcript. Adjust the font size for transcripts and live text without changing exported files. After scrolling away, jump back to the passage currently playing.
- **Reopening a recording.** If Android loses access to the audio, select the original file again. You can still read and export the text without it.

### Models and apps

- Liquid, PyQt and the TUI can share a model folder. Select it before downloading to avoid duplicate copies. Changing folders leaves existing files in place. On Android, choose a storage volume under **Models → Folder**.
- GigaAM Multilingual v2 RNN-T now runs on MLX on Apple Silicon. We fixed a Core ML issue with long recordings. With voice activity detection enabled, ONNX and MLX process phrases separately after pauses of at least 1.5 seconds, which helps when speakers switch languages.
- Liquid highlights buttons on hover. In Rust Liquid, expand the log below the progress bar to see whether the app is downloading a model, verifying files or transcribing audio.
- The apps now list model authors and licenses, including TinyASR. In the terminal, run `gigaam --licenses`.

### Upgrading

| System | File to choose under Assets |
|---|---|
| Apple Silicon Mac | `GigaAMLiquid-macos-arm64-v3.3.1.zip` for the native app or `GigaAMTranscriber-macos-app-v3.3.1.zip` for PyQt. |
| Intel Mac | `GigaAMTranscriber-macos-x86_64-app-offline-v3.3.1.zip` (macOS 13 or later). |
| Windows x64 | `GigaAMGUI-Rust-Liquid-windows-x64-setup.exe` for the installer or `GigaAMTranscriber-windows-x64.exe` for portable PyQt. |
| Linux x64 | `GigaAMGUI-Rust-Liquid-linux-x64.AppImage` or `GigaAMTranscriber-linux-x64` for PyQt. |

If your version has no update checker, install this release manually. **Upgrading from Android 3.8.0?** Install the new APK over the existing app. Use `GigaAM-3.8.1-arm64-v8a.apk` for most phones or `GigaAM-3.8.1-universal.apk` if you’re unsure. Android asks you to confirm installation.

**If you’re using Android Preview**, export your recordings and transcripts first. The stable app installs separately and cannot read your Preview history.

For subsequent updates, open **Settings → Updates** in Liquid, **Help → Check for Updates** in PyQt, or the update section in Rust Liquid or Android settings. Clients verify the signature of the release catalog. Desktop installation waits for active jobs to finish and leaves model weights unchanged.

In the terminal, `gigaam --check-update` checks for a release and `gigaam --update` installs it. The web panel shows update and model information. An administrator updates the server from the Docker Compose host.

Builds that include TinyASR are distributed under GPLv3. The release includes the application and library sources and a separate FFmpeg source archive for Android.

[Choosing an APK](https://github.com/dubr1k/GigaAMGUI/blob/main/android/RELEASE.md) · [Update settings](https://github.com/dubr1k/GigaAMGUI/blob/main/docs/UPDATES.md) · [Distribution terms](https://github.com/dubr1k/GigaAMGUI/blob/main/licenses/TinyASR-distribution.md)
