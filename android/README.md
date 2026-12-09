# GigaAM GUI для Android

Android-клиент для транскрибации и диаризации русской речи на устройстве.
Считает локально на модели GigaAM v3 через ONNX Runtime; сеть нужна только
для первой загрузки весов. План архитектуры — [ARCHITECTURE.md](ARCHITECTURE.md).

## Состояние

Готово:

- каркас приложения: один экран, тема Material 3, динамические цвета;
- сборка, линтер и тесты в CI;
- признаки лог-мел (64 канала, 16 кГц) с паритетом против настоящего
  `torchaudio` — модуль `core/features`;
- чтение WAV (PCM 8/16/24/32, float 32/64) и приведение к 16 кГц —
  модуль `core/media`;
- Silero VAD и сегментация речи с паритетом против `onnx-asr` — модуль
  `core/asr`;
- распознавание GigaAM v3 CTC (INT8) и сквозной пайплайн «аудио → текст с
  таймкодами» — модуль `core/asr`;
- рабочее приложение: выбор файла через системный диалог, извлечение
  аудиодорожки из видео и сжатых форматов (MediaExtractor + MediaCodec),
  прогресс, результат с таймкодами и копированием текста;
- журнал расшифровок: записи хранятся на устройстве в `filesDir/history`
  (один JSON на запись, атомарная запись, повреждённый файл не ломает
  список), открываются и удаляются из общего списка;
- выгрузка в семь форматов: текст, текст с таймкодами, текст со спикерами,
  спикеры с таймкодами, Markdown, SRT, VTT — правила и имена файлов те же,
  что у настольной версии (`src/core/formatters.py`, `src/utils/output_naming.py`);
- иконка из Liquid-версии: `assets/icon-liquid.png` → плотности mdpi…xxxhdpi
  и адаптивная иконка Android 8+ (фон — средний цвет значка, `#7A69D0`);
- загрузка весов из приложения: адреса, размеры и SHA-256 закреплены в
  `core/models`, докачка с места остановки, проверка файла после загрузки;
- пять моделей распознавания на выбор: GigaAM v3 CTC, GigaAM Multilingual
  CTC (21 язык), GigaAM v4 RNN-T, GigaAM Multilingual v2 RNN-T (пунктуация
  и регистр) и TinyASR (RU/EN/UK, INT4, ~40 МБ, нативный Rust-рантайм);
  выбор хранится в настройках, смена модели освобождает сессии;
- диаризация: сегментация pyannote powerset, эмбеддинги WeSpeaker resnet34,
  агломеративная кластеризация с cannot-link и подписи «Спикер 1…» в
  результате и во всех форматах выгрузки — модуль `core/diarization`;
- акцентные палитры: шесть цветов, отдельные варианты для светлой и тёмной
  темы, выбор сохраняется; системные цвета Android 12+ — по желанию.

## Очередь файлов и текст на лету

Выбор файлов множественный: пользователь отмечает несколько записей, они
обрабатываются по одной, каждая пополняет журнал. Сбой одного файла не
останавливает очередь, а список упавших показывается на экране результата.

Текст можно показывать по ходу распознавания — переключатель «Показывать текст
на лету» в шторке оформления, по умолчанию включён. Текст копится по мере
готовности реплик: у GigaAM это каждое обработанное окно, у TinyASR — каждая
порция слов из его собственного рантайма.

Дальше: ручное переименование спикеров.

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
./gradlew :core:features:test :core:media:test :core:asr:test \
  :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Отчёты: тесты — `*/build/reports/tests/`, находки линтера —
`app/build/reports/lint-results-debug.html`.

## Тесты и эталоны

Каждый модуль сверяется с эталоном, посчитанным настоящим инструментом:
признаки — с `torchaudio`, VAD — с `onnx-asr`, ресемплинг — с `torchaudio`,
разбор WAV — бит-в-бит с теми байтами, которые записала генерация. Эталоны
лежат в `src/test/resources` соответствующего модуля.

Пересобрать эталоны (нужны `torch`, `torchaudio`, `onnx-asr` в отдельном
окружении — системный Python и окружение Hermes для этого не годятся):

```
uv venv /tmp/gigaam-ref
uv pip install --python /tmp/gigaam-ref/bin/python \
  --index-url https://download.pytorch.org/whl/cpu torch torchaudio numpy
uv pip install --python /tmp/gigaam-ref/bin/python onnxruntime onnx-asr python-dotenv

/tmp/gigaam-ref/bin/python tools/generate_fbank_reference.py \
  --out core/features/src/test/resources/fbank --wav ../tests/fixtures/liquid_smoke.wav
/tmp/gigaam-ref/bin/python tools/generate_media_reference.py \
  --out core/media/src/test/resources/media
/tmp/gigaam-ref/bin/python tools/generate_vad_reference.py \
  --wav ../tests/fixtures/liquid_smoke.wav --model /path/silero_vad_16k_op15.onnx \
  --out core/asr/src/test/resources/vad --name single
```

Допуски выбраны по смыслу: признаки сверяются двухуровнево (значимые каналы
с точностью 2e-3 в лог-домене, каналы у пола логарифма — только на
разумность), вероятности VAD — до 1e-4, сегменты и регионы — точно.

Тесты VAD и распознавания требуют весов (в репозитории их нет), поэтому без
переменных окружения помечаются пропущенными, а не зелёными. В приложении
веса скачиваются кнопкой на стартовом экране: 216 МБ один раз, дальше работа
идёт без сети. Для ручной проверки без устройства файлы можно положить в
`filesDir/models` через `adb push`.

```
GIGAAM_VAD_MODEL=/path/silero_vad_16k_op15.onnx \
GIGAAM_CTC_MODEL=/path/v3_e2e_ctc.int8.onnx \
GIGAAM_CTC_VOCAB=/path/v3_e2e_ctc_vocab.txt \
./gradlew :core:asr:test
```

Модели берутся из `istupakov/gigaam-v3-onnx` и `istupakov/silero-vad-onnx`.

## Устройство проекта

```
android/
  app/                      приложение: экраны, тема, ресурсы
    src/main/kotlin/dev/dubr1k/gigaam/
      MainActivity.kt        единственная activity, включает edge-to-edge
      ui/GigaAmApp.kt        корневой экран: журнал, прогресс, результат
      ui/JournalContent.kt   список записей и карточка записи
      ui/theme/Theme.kt      Material 3, динамические цвета Android 12+
    src/test/kotlin/         тесты на JVM (Robolectric)
  core/features/            лог-мел признаки, чистый JVM
  core/media/               WAV, ресемплер до 16 кГц, чистый JVM
  core/asr/                 Silero VAD, сегментация речи и CTC, чистый JVM
  core/export/              семь форматов выгрузки, чистый JVM
  core/history/             журнал расшифровок (JSON-файл на запись), чистый JVM
  core/diarization/         сегментация, эмбеддинги и кластеризация спикеров
  core/tinyasr/             JNI-мост и сборка расшифровки из слов TinyASR
  native/                   C-обёртка TinyASR и скрипт сборки под Android
  tools/                    генераторы эталонов
  gradle/libs.versions.toml  единственное место с версиями зависимостей
```

Модули движка работают на чистом JVM: ONNX Runtime подключается как API
(`compileOnly` в модулях, `onnxruntime-android` в приложении), поэтому тесты
идут на хосте, а на телефоне используется та же библиотека под Android.
Ядро не знает про Android: всё, что считает числа, живёт в `core/*` и
проверяется на хосте.

## Ограничения текущей сборки

- Только `arm64-v8a`; для эмулятора добавьте `x86_64` в `abiFilters`
  (`app/build.gradle.kts`), иначе ONNX Runtime не загрузится.
- Отладочный APK — около 78 МБ, из них 36 МБ занимает `libonnxruntime.so`.
- Минимальная версия Android — 9 (API 28).
- Вёрстка проверена геометрическим тестом (`LayoutBoundsTest`): элементы не
  перекрываются и не выходят за экран при масштабе шрифта 1,0 / 1,5 / 2,0.
  Глазами на телефоне эта сборка пока не смотрелась — нужен скриншот.
- TinyASR распространяется под **GPLv3**: сборка с ним целиком становится
  GPLv3 (исходники GigaAM GUI остаются MIT). Веса скачиваются с GitHub
  закреплённой ревизии и проверяются по SHA-256 уже после распаковки.
- TinyASR работает на собственном рантайме: `libtinyasr_jni.so` собирается
  скриптом `native/build-tinyasr.sh` (нужны Rust и Android NDK 27) и в
  репозитории не хранится. Сборка идёт со `std` — она даёт многопоточность:
  на 17 секундах речи четыре потока против одного дают 1,8× (1853 мс против
  3418 мс), текст при этом совпадает побайтно.
- Качество диаризации на реальном двухголосом материале не измерялось: в
  репозитории нет такого аудио. Паритет с Python-эталоном проверен численно
  (сегментация 1,2e-7, эмбеддинги — косинус 0,9999999999996).
- Multilingual v2 занимает 1,2 ГБ и требует телефона с запасом памяти; на
  слабом устройстве разумнее v4 или v3.
- Проверка выполнена сборкой, тестами и линтером на хосте; запуск на телефоне
  этой сборкой не подтверждён.