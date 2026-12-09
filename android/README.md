# GigaAM GUI для Android

Android-клиент для транскрибации и диаризации русской речи на устройстве.
Считает локально на модели GigaAM v3 через ONNX Runtime; сеть нужна только
для первой загрузки весов. План архитектуры — [ARCHITECTURE.md](ARCHITECTURE.md).

## Состояние

Готово:

- каркас приложения: один экран, тема Material 3, динамические цвета;
- сборка, линтер и тесты в CI;
- признаки лог-мел (64 канала, 16 кГц) с паритетом против настоящего
  `torchaudio` — модуль `core/features`.

Дальше по плану: чтение аудио и VAD (M1), распознавание через ONNX Runtime
(M2), диаризация и экспорт (M3), экраны очереди и результата (M4).

## Что нужно для сборки

- JDK 21 (проверено на Temurin 21.0.13).
- Android SDK: `platforms;android-36`, `build-tools;36.0.0`, `platform-tools`.
- Переменная `ANDROID_HOME`, указывающая на каталог SDK.

Gradle 9.9.3 скачивается обёрткой `./gradlew` сам, отдельная установка не
нужна. Версия AndroidX подобрана под `compileSdk 36`: платформа 37 в
SDK-индексе пока недоступна, а свежие Compose и Core требуют именно её.

## Сборка и проверки

Команды выполняются из каталога `android/`.

Собрать отладочный APK:

```
./gradlew :app:assembleDebug
```

Файл появится в `app/build/outputs/apk/debug/app-debug.apk`. Установить на
подключённый телефон:

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Прогнать тесты, линтер и сборку:

```
./gradlew :core:features:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Отчёты: тесты — `*/build/reports/tests/`, находки линтера —
`app/build/reports/lint-results-debug.html`.

## Эталонные признаки

`core/features` сверяется с признаками, посчитанными настоящим `torchaudio`
по параметрам GigaAM. Эталоны лежат в
`core/features/src/test/resources/fbank/` рядом с `manifest.json`; в тесте
сверяются форма кадров, число мел-каналов и значения.

Пересобрать эталоны (нужны `torch` и `torchaudio` в отдельном окружении —
системный Python и окружение Hermes для этого не годятся):

```
uv venv /tmp/fbank-ref
uv pip install --python /tmp/fbank-ref/bin/python \
  --index-url https://download.pytorch.org/whl/cpu torch torchaudio numpy
/tmp/fbank-ref/bin/python tools/generate_fbank_reference.py \
  --out core/features/src/test/resources/fbank \
  --wav ../tests/fixtures/liquid_smoke.wav
```

Скрипт печатает для каждого случая число сэмплов, кадров и мел-каналов.

Допуск в тесте двухуровневый: значимые каналы сверяются с точностью 2e-3 в
лог-домене, каналы у нижнего пола логарифма — только на разумность. Эталон
посчитан в float32, наш расчёт идёт в double, поэтому побитового совпадения
не будет и не должно быть.

## Устройство проекта

```
android/
  app/                      приложение: экраны, тема, ресурсы
    src/main/kotlin/dev/dubr1k/gigaam/
      MainActivity.kt        единственная activity, включает edge-to-edge
      ui/GigaAmApp.kt        корневой экран
      ui/theme/Theme.kt      Material 3, динамические цвета Android 12+
    src/test/kotlin/         тесты на JVM (Robolectric)
  core/features/            лог-мел признаки, чистый JVM без Android
  tools/                    генератор эталонных признаков
  gradle/libs.versions.toml  единственное место с версиями зависимостей
```

Остальные модули движка появятся на следующих вехах: `core/media`
(декодирование), `core/asr`, `core/diarization`, `core/export`.

## Ограничения текущей сборки

- Только `arm64-v8a`; x86_64 нужен для эмулятора в отладочном варианте.
- Минимальная версия Android — 9 (API 28).
- Иконка приложения стандартная: фирменная появится вместе с экраном очереди.
- Проверка выполнена сборкой, тестами и линтером на хосте; запуск на телефоне
  этой сборкой не подтверждён.
