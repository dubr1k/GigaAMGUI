# GigaAMGUI 4.0.0

[Русский](#русский) · [English](#english)

## Русский

**GigaAMGUI 4.0 — наш новогодний релиз.** За этот год проект заметно вырос, и сегодня у приложения много пользователей. Спасибо, что рассказываете, как работаете с записями и чего вам не хватает. Именно по вашей просьбе в «Заметках» на Android появилась нумерация абзацев. С Новым годом!

Теперь по фразе в стенограмме можно найти нужный кадр и сохранить отрывок со звуком в MP4. Например, чтобы отправить коллеге объяснение диаграммы, найдите слова «на этом слайде» и выделите нужные предложения. Плеер сам определит начало и конец отрывка.

### Как найти и сохранить фрагмент

1. Откройте результат распознавания видео. Нажмите на слово в стенограмме — плеер перейдёт к этому месту. Если перемотать запись, в тексте подсветится соответствующее слово или реплика.
2. Выделите фразу и запустите воспроизведение выделения. На Android для этого нажмите на интервал времени. Плеер остановится в конце отрывка.
3. Чтобы сохранить отрывок, нажмите **MP4** и выберите новое имя файла. Исходная запись не изменится. Повторно распознавать её не нужно.

**Сохраните исходное видео.** Одного TXT для воспроизведения и экспорта недостаточно. Если в стенограмме есть метки времени только для реплик, в отрывок попадут реплики целиком.

### Видео или только звук

В режиме **Только аудио** текст занимает место видео. Нажмите **Видео**, чтобы снова видеть слайды. Позиция, скорость, громкость, выделение и правки сохранятся. Если запись была на паузе, она не запустится сама. Плеер запомнит режим для следующего видео. У аудиофайлов переключателя нет.

- **Liquid на Mac.** В боковом меню под «Обработкой» появился **«Результат»**. Если меню скрыто, нажмите «Результат» рядом с журналом обработки. Видео можно вынести в отдельное окно или развернуть двойным щелчком на весь экран.
- **PyQt.** Если вы нажали «К обработке», вернитесь к стенограмме через **Обработка → Результат**. В редакторе **F5** запускает звук с курсора, **F6** ставит на паузу.
- **Rust Liquid на Windows и Linux.** Чтобы отдать больше места стенограмме или видео, потяните разделитель между ними.
- **Android.** На вертикальном экране видео находится над текстом, на широком горизонтальном — рядом с ним. На совместимых устройствах доступен режим «Картинка в картинке».

**В браузере.** Если после перезагрузки страницы запись недоступна, нажмите **Открыть запись** и выберите исходный файл. Для просмотра он останется на устройстве. При нажатии **Скачать MP4** браузер запросит разрешение отправить на сервер **весь исходный файл**. Ограничения для отрывка — 10 минут и 256 МиБ. После передачи сервер удалит временные файлы.

### Android: как сверить заметку с ответом модели

Откройте заметку и выберите **⋮ → Нумерация абзацев**. Каждая непустая строка получит номер: `[1]`, `[2]` и так далее. Номера сохранятся в заметке и попадут в текст для постобработки. Если вы добавили абзац, повторите команду: номера обновятся без дублей. Исходная стенограмма в журнале не изменится.

Пример запроса к модели:

> Перепиши текст. В начале каждого абзаца укажи номер исходного абзаца в квадратных скобках. Если объединяешь два абзаца, сохрани оба номера, например [3] [4].

### Как обновиться

У приложения на компьютере и на Android теперь один номер версии — **4.0.0**. Для работы плеера не нужно переходить на модель GigaAM v4. На Mac с Apple Silicon выберите **Liquid Offline**, если хотите распознавать речь без сети уже при первом запуске.

**Что изменится при следующем обновлении.** В новой версии список изменений можно прочитать прямо в приложении. Заголовки, списки, цитаты и таблицы отображаются без служебных символов Markdown. В Liquid на Mac нажмите стрелки рядом с «Что изменилось», чтобы развернуть текст. Если вы ещё на старой версии, она покажет это описание в прежнем виде.

На Android установите один APK поверх прежней стабильной версии. **Не удаляйте приложение при ошибке установки:** вместе с ним можно потерять записи и заметки.

## Какой файл выбрать · Which file to choose

| Платформа / Platform | Сборка / Package |
|---|---|
| macOS · Apple Silicon | `GigaAMLiquid-macos-arm64-v4.0.0.zip` · `GigaAMLiquid-macos-arm64-offline-v4.0.0.zip` |
| macOS · Intel | `GigaAMTranscriber-macos-x86_64-app-offline-v4.0.0.zip` (PyQt) |
| Windows x64 | `GigaAMGUI-Rust-Liquid-windows-x64-setup.exe` · `GigaAMTranscriber-windows-x64.exe` (PyQt) |
| Linux x64 | `GigaAMGUI-Rust-Liquid-linux-x64.AppImage` · `GigaAMTranscriber-linux-x64` (PyQt) |
| Android 9+ · большинство телефонов / most phones | `GigaAM-4.0.0-arm64-v8a.apk` |
| Android 9+ · архитектура неизвестна / unsure which to use | `GigaAM-4.0.0-universal.apk` |

## English

**GigaAMGUI 4.0 is our New Year’s release.** The project has grown a lot over the past year, and many people now use the app. Thank you for telling us how you work with recordings and what would make that easier. One of your suggestions led us to add paragraph numbering to Notes on Android. Happy New Year!

You can now find a scene by its transcript and save it as an MP4 with sound. To share a chart explanation, for example, find “on this slide” in the transcript and select the explanation. You don’t have to mark the start and end on the timeline.

### Find and save a clip

1. Open the transcription result for a video. Click or tap a word to jump to that point. Seek in the player to highlight the corresponding word or segment.
2. Select a passage and play the selection. On Android, tap the time range. Playback stops at the end of the passage.
3. Choose **MP4** and give the clip a new file name. The original stays intact. No second transcription is needed.

**Clip boundaries depend on the timestamps.** If the model provides only segment times, the clip includes the full segments you selected. Keep the original video for playback and export. A plain TXT transcript is not enough.

### Switch between video and audio

Choose **Audio only** to give the transcript more space. Switch back to **Video** to see the slides. The player keeps your position, speed, volume, selection and edits. Paused playback stays paused. The player remembers your choice for the next video and hides the switch for audio files.

- **Liquid on Mac.** Open **Result** below **Processing** in the sidebar. If the sidebar is hidden, use **Result** next to the processing log. Open the video in a separate window or double-click it for full screen.
- **PyQt.** After choosing **Back to processing**, use **Processing → Result** to reopen the transcript. In the editor, press **F5** to play from the cursor or **F6** to pause.
- **Rust Liquid on Windows and Linux.** Drag the divider to give the video or transcript more room.
- **Android.** The video appears above the transcript in portrait mode and beside it in landscape when there’s enough room. Picture-in-picture is available on supported devices.

**In the browser**, use **Open recording** to reconnect the original file after a page reload. Playback is local. **Download MP4** asks for permission to upload **the entire source file** to the server. Clips are limited to 10 minutes and 256 MiB. The server removes temporary files after the transfer.

### Android: compare a rewritten note with the original

Open a note and choose **⋮ → Number paragraphs**. Each nonblank line gets a number such as `[1]` or `[2]`. The numbers are saved in the note and included in the text sent for post-processing. Run the command again after adding a paragraph to refresh the numbers without duplicating them. The original journal transcript stays unchanged.

Example prompt:

> Rewrite the text. Start each paragraph with its original number in square brackets. If you combine two paragraphs, keep both numbers, for example [3] [4].

### Updating

The desktop and Android apps now share the same version number: **4.0.0**. The player does not require the GigaAM v4 model. On Apple Silicon, choose **Liquid Offline** to transcribe without a network connection from the first launch.

**The next time you check for updates**, you can read formatted release notes in the app. Headings, lists, quotes and tables replace raw Markdown. In Liquid on Mac, use the arrows next to **What’s New** to expand the notes. If you’re still on an older version, it will display these notes as before.

On Android, install one APK over the previous stable version. **Do not uninstall the app if the update fails:** you could lose recordings and notes.
