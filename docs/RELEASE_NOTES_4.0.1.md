# GigaAMGUI 4.0.1

[Русский](#русский) · [English](#english)

## Русский

Если у ведущего и гостя отдельные микрофоны, теперь из двух записей можно получить одну стенограмму. В классическом приложении PyQt и в CLI появился режим «Подкаст / интервью» ([#92](https://github.com/dubr1k/GigaAMGUI/issues/92)). Он не требует модели диаризации: программа знает, кому принадлежит каждая дорожка.

1. Экспортируйте дорожки из аудиоредактора от одной точки. Оставьте тишину до первой реплики, иначе ответы сдвинутся.
2. Добавьте в очередь по одному файлу на участника. Первый получит подпись «Спикер №1», второй — «Спикер №2».
3. В разделе «Диаризация спикеров» включите «Подкаст / интервью: один файл на спикера», выберите форматы и запустите обработку.

В каждом формате получится один общий файл. Например, если выбрать TXT и SRT, программа сохранит `podcast_diarize.txt` и `podcast.srt`. Одновременные реплики попадут в текст обе. В CLI добавьте `--podcast` и передайте каждую дорожку через `-f`.

> Программа объединяет текст, а не аудио. Если все голоса уже записаны в одном файле, используйте обычную диаризацию.

**Длинные записи на Android.** Исправили ошибку «Не хватило памяти» при обработке длинных записей ([#91](https://github.com/dubr1k/GigaAMGUI/issues/91)). Теперь приложение читает звук частями и для распознавания, и для разделения спикеров. Для записи на 90 минут оставьте около 330 МиБ свободного места под временный файл. После обработки приложение освобождает это место.

**Как обновиться.** В PyQt выберите «Справка → Проверить обновления…». На Android откройте «Настройки → Обновления приложения» или установите подходящий APK поверх прежней стабильной версии. Удалять приложение не нужно.

| Платформа / Platform | Сборка / Package |
|---|---|
| Windows x64 · PyQt | `GigaAMTranscriber-windows-x64.exe` |
| Linux x64 · PyQt | `GigaAMTranscriber-linux-x64` |
| macOS · Apple Silicon · PyQt | `GigaAMTranscriber-macos-app-v4.0.1.zip` |
| macOS · Intel · PyQt | `GigaAMTranscriber-macos-x86_64-app-offline-v4.0.1.zip` |
| Android 9+ · ARM64 | `GigaAM-4.0.1-arm64-v8a.apk` |
| Android 9+ · архитектура неизвестна / unsure which to use | `GigaAM-4.0.1-universal.apk` |

## English

If the host and guest recorded separate tracks, the classic PyQt app and CLI can now turn them into one transcript ([#92](https://github.com/dubr1k/GigaAMGUI/issues/92)). Each track identifies its speaker, so no diarization model is needed.

1. Export every track from the same starting point. Keep leading silence to preserve timing.
2. Add one file per participant. Speaker numbers follow the queue order.
3. Under **Speaker diarization**, select **Podcast / interview: one file per speaker**, choose your formats and start processing.

Each format produces one combined document. Selecting TXT and SRT, for example, creates `podcast_diarize.txt` and `podcast.srt`. Both voices are retained when speakers talk over each other. In the CLI, use `--podcast` and pass each track with `-f`.

> This mode merges text, not audio. For an existing mix with all speakers in one file, use regular diarization.

**Long recordings on Android.** Fixed an out-of-memory error when processing long recordings ([#91](https://github.com/dubr1k/GigaAMGUI/issues/91)). Speech recognition and speaker diarization now read audio in chunks. Allow about 330 MiB of temporary storage for a 90-minute recording. The app frees this space after processing.

**Updating.** In PyQt, use Help → Check for updates. On Android, open Settings → App updates or install the matching APK over the previous stable version. Do not uninstall the app first.
