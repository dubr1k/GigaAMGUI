<p align="center">
  <img src="assets/banner.png" alt="GigaAMGUI — GigaAM v3 Transcriber: быстрая и точная транскрибация русской речи из аудио и видео" width="900">
</p>

# GigaAM v3 Transcriber

[![Python 3.10+](https://img.shields.io/badge/Python-3.10%2B-blue)](https://www.python.org/)
[![Desktop: PyQt6](https://img.shields.io/badge/Desktop-PyQt6-41CD52)](https://www.riverbankcomputing.com/software/pyqt/)
[![macOS: Swift](https://img.shields.io/badge/macOS-Liquid%20Glass-000000?logo=apple)](#gigaam-liquid--нативное-приложение-для-macos)
[![API: FastAPI](https://img.shields.io/badge/API-FastAPI-009688)](https://fastapi.tiangolo.com/)
[![Web: Docker](https://img.shields.io/badge/Web-Docker-2496ED)](https://www.docker.com/)
[![GitHub stars](https://img.shields.io/github/stars/dubr1k/GigaAMGUI?style=social)](https://github.com/dubr1k/GigaAMGUI/stargazers)

**🇷🇺 Русский** · [🇺🇸 English](README_EN.md)

Программа для расшифровки русской речи из аудио и видео на модели
**GigaAM-v3** от SaluteDevices. Работает локально: файлы никуда не
отправляются. Умеет разделять говорящих, делать субтитры, чистить шум и
пересказывать расшифровку через LLM.

На компьютере доступны **GigaAM Liquid** для macOS, Rust Liquid для Windows и
Linux, приложение на PyQt, командная строка, REST API, MCP, веб-панель и TUI.
На Android [GigaAM GUI](android/README.md) распознаёт речь прямо на устройстве.

## Содержание

- [Как это выглядит](#как-это-выглядит)
- [Что умеет](#что-умеет)
- [Установка готовых сборок](#установка-готовых-сборок)
- [GigaAM Liquid — нативное приложение для macOS](#gigaam-liquid--нативное-приложение-для-macos)
- [Запуск из исходников](#запуск-из-исходников)
- [Интерфейсы](#интерфейсы)
- [Live: запись и расшифровка в реальном времени](#live-запись-и-расшифровка-в-реальном-времени)
- [LLM: выжимки, задачи и свои промпты](#llm-выжимки-задачи-и-свои-промпты)
- [Субтитры](#субтитры)
- [Диаризация — кто говорит](#диаризация--кто-говорит)
- [Подготовка аудио и шумоподавление](#подготовка-аудио-и-шумоподавление)
- [Движок распознавания (ASR backend)](#движок-распознавания-asr-backend)
- [Где хранятся модели и данные](#где-хранятся-модели-и-данные)
- [Офлайн-сборки](#офлайн-сборки)
- [Веб-панель в Docker](#веб-панель-в-docker)
- [Структура репозитория](#структура-репозитория)
- [Благодарности](#благодарности)

## Как это выглядит

### GigaAM Liquid (macOS)

| Обработка | Live |
|---|---|
| ![Liquid — обработка](assets/screenshots/liquid-processing-light.png) | ![Liquid — Live](assets/screenshots/liquid-live-light.png) |

| LLM: провайдер найден автоматически | Настройки → LLM: найденные CLI |
|---|---|
| ![Liquid — LLM](assets/screenshots/liquid-llm-light.png) | ![Liquid — инструменты LLM](assets/screenshots/liquid-settings-llm-light.png) |

Тёмная тема: [обработка](assets/screenshots/liquid-processing-dark.png) ·
[Live](assets/screenshots/liquid-live-dark.png) ·
[LLM](assets/screenshots/liquid-llm-dark.png) ·
[настройки LLM](assets/screenshots/liquid-settings-llm-dark.png).

### Классическое приложение (PyQt, Windows / macOS / Linux)

| Обработка | LLM |
|---|---|
| ![PyQt — обработка](assets/screenshots/pyqt-processing-light.png) | ![PyQt — LLM](assets/screenshots/pyqt-llm-light.png) |

| Настройки LLM: таблица инструментов | Тёмная тема |
|---|---|
| ![PyQt — настройки LLM](assets/screenshots/pyqt-llm-settings-light.png) | ![PyQt — тёмная тема](assets/screenshots/pyqt-processing-dark.png) |

### Терминальный интерфейс (TUI, macOS / Linux)

| Распознавание: пакет из трёх файлов | Пакет готов: итоги и результаты |
|---|---|
| ![TUI — распознавание](assets/screenshots/tui-processing.png) | ![TUI — пакет готов](assets/screenshots/tui-batch-done.png) |

| F9: сохранённые результаты | F2: выжимка через Claude Code |
|---|---|
| ![TUI — результаты](assets/screenshots/tui-results.png) | ![TUI — LLM](assets/screenshots/tui-llm.png) |

| F3: найденные LLM CLI с версиями | Справка: клавиши и команды |
|---|---|
| ![TUI — выбор LLM-провайдера](assets/screenshots/tui-settings-llm.png) | ![TUI — справка](assets/screenshots/tui-help.png) |

## Что умеет

**Расшифровка**

- Пакетная обработка файлов и целых папок (с подпапками), drag & drop,
  загрузка по ссылке через `yt-dlp`.
- Экспорт в `txt`, `txt` с таймкодами, `md`, `srt`, `vtt`, а с диаризацией —
  текст с именами говорящих (с таймкодами и без).
- Три движка на выбор: MLX на Apple Silicon (самый быстрый на Mac), ONNX
  Runtime (без PyTorch, работает на CPU, CUDA, CoreML, DirectML) и PyTorch.
- Умная подготовка звука: приложение само оценивает запись и при
  необходимости нормализует громкость, убирает шум лёгким фильтром или
  DeepFilterNet — только если это реально улучшает результат.

**Говорящие и субтитры**

- Для разделения говорящих в PyQt и CLI выберите pyannote Community-1,
  pyannote 3.1, ONNX (pyannote + WeSpeaker) или NVIDIA Streaming Sortformer v2.1.
- SRT/VTT режутся на короткие фразы по пунктуации и таймстампам слов;
  число строк и ширина строки настраиваются, не влияя на TXT/MD.

**Реальное время**

- Вкладка Live: микрофон, системный звук или оба сразу, отдельная дорожка
  на каждый источник, диаризация «на лету» или после остановки, плавающий
  оверлей с текстом и вопросами ассистенту.

**LLM-постобработка**

- Готовые режимы «Выжимка» и «Задачи» плюс свой промпт.
- В настройках LLM API поле «Таймаут, сек» задаёт, сколько ждать ответа
  или очередной порции данных от сервера. По умолчанию это 180 секунд.
  Для медленного локального сервера укажите большее целое число и сохраните настройки.
- Провайдеры: любой OpenAI-совместимый или Anthropic API, а также локальные
  CLI — Claude Code, Codex, OpenCode, Pi, oh-my-pi и произвольная команда.
- CLI-инструменты находятся автоматически (в том числе из homebrew, npm,
  bun, nvm — даже когда приложение запущено из Finder или Dock), их статус и
  версия видны в настройках.

**Прочее**

- Русский и английский интерфейс, светлая и тёмная темы, журнал событий,
  прогресс по стадиям, отмена очереди.
- Веб-панель с авторизацией, прогрессом по SSE, восстановлением задач после
  перезапуска и защищённым Docker-образом.

## Установка готовых сборок

Скачайте файл под свою систему со страницы
[Releases](https://github.com/dubr1k/GigaAMGUI/releases). У классической программы
две версии: **обычная** докачивает модели при первом запуске, **офлайн**
(`*-offline*`) содержит базовый набор ONNX-моделей и не требует ни сети, ни
токена Hugging Face — см. [Офлайн-сборки](#офлайн-сборки).

| Система | Что скачать |
|---|---|
| macOS, Apple Silicon — нативное приложение | `GigaAMLiquid-macos-arm64-<версия>.zip` |
| macOS, Apple Silicon — классическое PyQt | `GigaAMTranscriber-macos-app-<версия>.zip` |
| macOS, Intel | `GigaAMTranscriber-macos-x86_64-app-offline-<версия>.zip` (только офлайн, ONNX + CoreML, macOS 13+) |
| Windows x64 | `GigaAMTranscriber-windows-x64.exe` или `…-offline.zip` |
| Linux x64 | `GigaAMTranscriber-linux-x64` или `…-offline.zip` |
| Android 9 и новее | `GigaAM-3.8.0-arm64-v8a.apk` для большинства телефонов, `GigaAM-3.8.0-universal.apk` при сомнениях |

**Android.** Установите один APK. Отдельные варианты для `armeabi-v7a`, `x86`
и `x86_64` занимают меньше места, чем универсальный. Скачайте нужные модели
в приложении. Если уже установлена предварительная версия, сначала экспортируйте
записи и расшифровки: данные не переносятся автоматически. Подробнее —
[как выбрать APK и сохранить данные](android/RELEASE.md).

Сборки для macOS подписаны ad-hoc, поэтому при первом открытии Gatekeeper
может отказать. Откройте приложение через правый клик → «Открыть», либо
снимите карантин:

```bash
xattr -dr com.apple.quarantine /Applications/GigaAMLiquid.app
```

Windows-сборка портативная: распакуйте и запустите `.exe`. Путь к папке с
моделями не должен содержать кириллицу — некоторые нативные библиотеки с ней
не работают.

## GigaAM Liquid — нативное приложение для macOS

**GigaAM Liquid** — отдельный клиент на Swift/AppKit с интерфейсом в стиле
Liquid Glass (macOS 26; на macOS 13–15 используется обычное размытие).
Внутри архива один `GigaAMLiquid.app`: вся обработка выполняется встроенным
Python-движком, который лежит в `Contents/Resources` и запускается как
фоновый процесс. Отдельно ставить Python не нужно.

Что есть в приложении:

- **Обработка** — перетащите файлы или вставьте ссылку на медиа; форматы
  вывода, диаризация, число говорящих и настройки субтитров — на той же
  странице. Готовый текст и файлы — на странице «Результат».
- **Live** — микрофон и/или системный звук (ScreenCaptureKit), запись
  дорожек, расшифровка по мере записи, вопросы ассистенту по текущей записи.
- **LLM** — выжимка, задачи или свой промпт для любого транскрипта; рядом с
  выбранным провайдером показывается его статус (`● 18.2.5`, `○ не найден`).
- **Настройки → LLM** — таблица всех CLI-инструментов со статусом, версией и
  путём; кнопки «Обзор…», «Проверить», «Пересканировать»; аргументы и
  внутренний провайдер для каждого CLI; переключатель «Разрешить инструменты
  и сессии агента».
- **Журнал**, **API** (примеры запросов к REST-серверу), **Настройки**
  (модель, движок, диаризация, аудио, пути, тема, язык).

Разрешения: **Микрофон** — для записи голоса, **Запись экрана** — для
системного звука (так устроен ScreenCaptureKit). Токен Hugging Face и ключ
API хранятся в Связке ключей.

Собрать самостоятельно:

```bash
# движок (PyInstaller, 5–20 минут)
bash packaging/build_exe_mac.sh              # → dist/GigaAMTranscriber.app
# нативный клиент
swift build -c release --package-path macos/GigaAMLiquid
```

Точная сборка бандла (Info.plist, вложение движка, подпись) описана в
`.github/workflows/build.yml`, шаг «Assemble and verify app bundle». Для
разработки достаточно `swift run --package-path macos/GigaAMLiquid` из корня
репозитория — клиент найдёт `.venv/bin/python` проекта сам.

## Запуск из исходников

Нужен Python 3.10+ и `ffmpeg` в `PATH`.

```bash
git clone https://github.com/dubr1k/GigaAMGUI.git
cd GigaAMGUI
cp .env.example .env
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
python -m pip install -r requirements.txt
ffmpeg -version
python app.py
```

Для загрузки Community-1 примите условия
[`pyannote/speaker-diarization-community-1`](https://huggingface.co/pyannote/speaker-diarization-community-1)
и укажите read-токен Hugging Face в `.env` (`HF_TOKEN=…`). Для локального
снимка или уже закэшированной модели токен не обязателен. ONNX-диаризация и
Sortformer токена не требуют.

Дополнительные наборы зависимостей:

```bash
python -m pip install -r requirements-live-macos.txt     # Live на macOS 13+
python -m pip install -r requirements-live-windows.txt   # Live на Windows (PyAudioWPatch)
python -m pip install -r requirements-live-linux.txt     # Live на Linux (+ libportaudio2 pulseaudio-utils libasound2-plugins)
python -m pip install -r requirements-sortformer.txt     # NVIDIA Sortformer (тянет NeMo)
python -m pip install -r requirements-macos-mlx.txt      # MLX на Apple Silicon
```

Для видеокарт RTX 50xx (Blackwell) сначала поставьте совместимый PyTorch:

```bash
python -m pip install torch==2.8.0 torchvision==0.23.0 torchaudio==2.8.0 --index-url https://download.pytorch.org/whl/cu128
python -m pip install -r requirements.txt
```

## Интерфейсы

| Интерфейс | Запуск | Когда удобен |
|---|---|---|
| Android | [Установить APK](android/RELEASE.md) | Диктофон и расшифровка файлов без компьютера |
| GigaAM Liquid (macOS) | `GigaAMLiquid.app` | Повседневная работа на Mac |
| Классический GUI (PyQt) | `python app.py` | Windows, Linux, macOS |
| CLI | `python cli.py -f audio.wav -o output` | Скрипты и пакетная автоматизация |
| REST API | `python api.py` | Интеграции, совместим с OpenAI Audio API: [docs/API.md](docs/API.md) |
| MCP-сервер | `gigaam mcp` | ИИ-агенты (Claude Code, Codex, Cursor): [docs/MCP.md](docs/MCP.md) |
| Веб-панель | `docker compose up -d --build gigaam-web` | Сервер в локальной сети: `http://127.0.0.1:8001/` |
| TUI *(preview)* | `cd tui && cargo run --release` | Очередь задач в терминале |

Установить TUI одной командой:

```bash
curl -fsSL https://raw.githubusercontent.com/dubr1k/GigaAMGUI/main/scripts/install_tui.sh | bash
gigaam
```

Обновить: `gigaam --update` (сохраняет выбранную модель и не пересобирает
окружение; `--fresh` у установщика — переустановить с нуля). Версия:
`gigaam --version`. Если TUI запущен на машине, где уже установлен PyQt- или
Liquid-клиент (найден `user_settings.json`), настройки (backend, модель,
провайдер LLM, форматы, диаризация…) общие для обеих программ. TUI записывает
только те настройки, которые вы изменили в нём самом: правки, сделанные в
другой программе, пока TUI открыт, не откатываются, а значения, которые эта
сборка TUI не умеет использовать (например, MLX на Linux), не затираются.
TUI подхватывает чужие изменения при следующем запуске.

**Интерфейс TUI 2.2.1.** Интерфейс по-русски по умолчанию; `/lang ru|en` (или
строка «Язык» в настройках, флаг `--lang en` при запуске) переключает язык и
сохраняет его в общую с настольным приложением настройку `language`. Четыре
вкладки — **Обработка**, **LLM**, **Настройки**, **Журнал** — переключаются
клавишами F1–F4, Tab/Shift+Tab или щелчком по заголовку. На вкладке «Обработка»
слева очередь файлов, справа панель параметров (движок, модель, форматы,
диаризация, спикеры, звук, папка): стрелка → переводит курсор на панель,
Enter или клик открывает меню значения. Строка «▶ Далее:» под основной областью
подсказывает следующий шаг (вставить путь → `s` запустить → `L` выжимка через
LLM → F9 сохранённые файлы / F2 ответ); `?` открывает справку со всеми клавишами и
командами. Мышь включена: клики по вкладкам, кнопкам, строкам очереди и
настроек, колёсико прокручивает списки; `/mouse off` (или строка «Мышь» в
настройках) отдаёт мышь терминалу для выделения текста — либо зажмите Shift
(Linux/Windows) или Option (macOS). `/settings` открывает вкладку «Настройки»
(это список строк: Enter или клик меняет значение), а не отдельное меню.

**Очередь и ввод.** Перетаскивание или вставка добавляет файлы в рамку очереди
без Enter; папки обходятся рекурсивно в фоне, неподдерживаемые файлы пропускаются.
Повторный путь выделяет уже добавленный файл и не сбрасывает его результат.
«Добавить» / Insert / `/add` открывает подписанное поле ручного ввода;
стрелки, Home/End, Backspace/Delete и Ctrl+U редактируют текст, Esc закрывает поле.
Вне редактирования Delete / × удаляет одну запись, «Вернуть» / Ctrl+Z / `/undo`
восстанавливает последнее удаление. «Полный путь» раскрывает путь и сведения
выбранного файла. На узком экране питомец скрывается, освобождая место очереди.
Пути читаются одинаково везде (поле ввода, `/output`, `/llm-file`, headless):
`My\ Dir` и `"My Dir"` — одна папка с пробелом, `~/…` — домашняя папка,
`file://…` раскодируется полностью. На Windows `\` — разделитель пути, а не
экранирование. `/output <папка>` создаёт папку и запоминается между
запусками; `/output -` возвращает сохранение рядом с каждым файлом.
`f` / F8 включает и выключает субтитры SRT, не трогая остальные выбранные
форматы.

`s` / F5 запускает только ожидающие файлы. Enter на записи / «Действия»
позволяет повторить ошибки (`/retry`) или обработать выбранный файл
(`/run-selected`); повтор готового результата требует подтверждения.
Запуск блокируется сразу, до ответа worker. «Очистить» / `/clear` отменяет
незавершённое добавление и очищает только очередь — готовые файлы и результаты
сессии сохраняются. Ошибки добавления видны в журнале; `/retry-input` повторяет
последний неудачный блок, сохранённый при новом вводе или потере связи.
Буквенные сочетания имеют русские алиасы; F1–F12 работают независимо от раскладки.

**Связь и остановка.** При запуске TUI проверяет совместимость worker и ждёт
готовности движка, не блокируя интерфейс. При потере связи — Ctrl+R,
`/reconnect` или «Переподключить»: очередь и результаты сохраняются,
предыдущее задание не запускается повторно. Переподключение разрешено только
после подтверждённого завершения старого worker; если завершение не
подтвердилось (например, дочерний процесс ещё держит канал), Ctrl+R повторяет
остановку. Закрытие окна терминала (SIGHUP) и `kill` (SIGTERM) завершают TUI
так же, как обычный выход: терминал восстанавливается, worker и запущенные им
CLI останавливаются. Добавление файлов, на которое worker не ответил за 120 с,
отменяется с сообщением, ввод сохраняется.
Во время ASR Esc / «Остановить» прерывает текущий файл (его результаты не
сохраняются, файл отмечается как прерванный) и останавливает очередь;
во время LLM Esc / «Отменить запрос» запрашивает отмену. Ещё Esc / «Прервать сейчас»
открывает подтверждение: Yes завершает worker с его дочерними процессами, No/Esc
возвращает к ожиданию мягкой остановки. Незавершённый вывод может потеряться;
удалённый API способен продолжить обработку на своей стороне.
Большие ответы не обрезаются как журнал: TUI принимает JSON-сообщения до 8 МиБ;
превышение даёт ошибку связи, а не бесконечное ожидание. Для ASR worker передаёт
TUI только статусы и пути результатов, сами транскрипты сохраняются в файлах.
Папка, в которой слишком много файлов для одного ответа, добавляется с понятной
ошибкой «добавьте частями» вместо обрыва связи; имена файлов не в UTF-8
показываются в журнале как ошибка. Протокол всегда в UTF-8, в том числе на
Windows с кириллическими путями.

**Прогресс и результаты.** «Всего» относится к партии, ниже — процент текущего
файла; подготовка без оценки обозначается «—». Итог показывает готовые,
ошибочные, не начатые и прерванные файлы и время работы. F9 / «Результаты»
(также `r`/`к`, когда есть результаты) открывает список сохранённых файлов сессии
даже после очистки очереди. Стрелки выбирают файл, PgUp/PgDn прокручивают полный
путь, Enter открывает текстовый результат системным просмотрщиком, O — папку,
Esc закрывает список. Ничего не открывается автоматически; пропавший файл
показывает ошибку. Сейчас список хранит результаты ASR и последнего запуска LLM;
история прежних LLM-запусков ещё не добавлена. Восстановление терминала проверено на macOS при обычном выходе,
сбое worker и раскрутке стека после panic (текст panic остаётся в обычном
экране терминала); Windows пока проверен только компиляцией.

**Цветовые темы.** `/theme` без аргумента открывает прокручиваемый список
из 102 схем, `/theme dark-monokai` включает схему по имени (Tab дописывает
имя), строка «Тема» в настройках открывает тот же список, а флаг
`--theme NAME` задаёт схему на один запуск. Выбор хранится в
`tui_settings.json`. В комплекте `default` (прежние цвета), `mono` (только
цвета терминала, выделение — жирным и инверсией), наша `dark-hermes-pink` и
99 палитр из [oh-my-pi](https://github.com/can1357/oh-my-pi) (MIT, текст
лицензии — `tui/themes/LICENSE-oh-my-pi`): например `dark-tokyo-night`,
`dark-gruvbox`, `light-github`, `light-solarized`. Схемы `light-*` рассчитаны
на светлый фон терминала, `dark-*` — на тёмный.

**Headless / для агентов.** `gigaam transcribe FILE... [опции]` и
`gigaam llm FILE... --mode summary [опции]` работают без интерфейса: одна
строка на файл на stdout, `--json` — построчный поток событий воркера, коды
выхода `0`/`1`/`2`/`3` (`3` — воркер недоступен, см. `gigaam --update`).
Ctrl+C или SIGTERM останавливают воркер вместе с запущенными им CLI; если
воркер падает посреди работы, команда завершается сразу с кодом `3`.
Контракт для агентов — `skills/gigaam/SKILL.md`; `gigaam --install-skill`
ставит его в `~/.claude/skills`, `~/.codex/skills`, `~/.agents/skills`.

## Live: запись и расшифровка в реальном времени

Вкладка Live есть в Liquid и в PyQt. Источники — микрофон, системный звук
или оба одновременно, для каждого выбирается своё устройство. По желанию
сохраняются `mic.wav`, `system.wav` и, при двух источниках, `mix.wav`.
После остановки доступны те же форматы экспорта, что и при обычной
обработке.

Диаризация в Live работает в трёх режимах: выключена, анонимная оценка в
реальном времени (метки могут уточняться в последние 10 секунд) или полная
обработка после остановки. Кнопка «Оверлей» открывает плавающее окно поверх
других приложений с финальным и промежуточным текстом; там же можно задать
LLM вопрос по уже расшифрованному.

Платформы:

- **macOS 13+** — микрофон через `sounddevice` (разрешение Microphone),
  системный звук через ScreenCaptureKit (разрешение Screen Recording).
- **Windows** — `requirements-live-windows.txt` (PyAudioWPatch, loopback
  WASAPI).
- **Linux** — `requirements-live-linux.txt` плюс системные `libportaudio2`,
  `pulseaudio-utils`, `libasound2-plugins`. Системный звук берётся только из
  существующего monitor-источника PipeWire/PulseAudio: приложение находит
  его через `pactl`, открывает поток на ALSA-агрегате `pulse` и переключает
  на выбранный монитор через `move-source-output`. Если переключить не
  удалось, сессия завершается ошибкой, а не пишет микрофон вместо системного
  звука.

Портативные и офлайн-сборки уже содержат всё для Live (включая PortAudio на
Linux); команды выше нужны только при запуске из исходников.

## LLM: выжимки, задачи и свои промпты

Страница LLM принимает готовые транскрипты (файлы или вставленный текст) и
прогоняет их через выбранную модель в одном из режимов: **Выжимка**,
**Задачи** или **Свой промпт**. Результат сохраняется в `txt`, `md` или
`docx` рядом с транскриптом или в выбранную папку.

### Провайдеры

| Провайдер | Как работает |
|---|---|
| **API** | Любой OpenAI-совместимый endpoint или Anthropic Messages API. Тип определяется по URL. Ретраи на 429/5xx с учётом `Retry-After`. Google Gemini подключается через `https://generativelanguage.googleapis.com/v1beta/openai/`. |
| **Claude Code** | `claude -p` — локальный CLI Anthropic. |
| **Codex** | `codex exec` — CLI OpenAI. Модель выбирает сам клиент. |
| **OpenCode** | `opencode run`, модель в формате `provider/model`. |
| **Pi** | `pi -p`; можно задать внутренний provider (anthropic, openai, google…). |
| **oh-my-pi** | `omp -p` — форк pi с 60+ провайдерами; модель задаётся нечётко (`opus`, `gpt-5.2`, `openai/gpt-5.2`). |
| **Другое** | Своя команда: промпт передаётся последним аргументом и в stdin; напишите `{stdin}` в аргументах, чтобы передавать только через stdin. |

### Как находятся CLI

Приложение, запущенное из Finder, Dock или ярлыка, получает «пустой» системный
`PATH` и не видит `claude`, `omp` или `codex`, установленные через homebrew,
npm, bun или nvm. Поэтому поиск устроен так:

1. проверяется `PATH` процесса и типичные каталоги установки —
   `/opt/homebrew/bin`, `/usr/local/bin`, `~/.local/bin`, `~/.bun/bin`,
   `~/.npm-global/bin`, `~/.volta/bin`, `~/.cargo/bin`, все версии nvm, pnpm;
   на Windows — `%APPDATA%\npm`, scoop, bun, pnpm;
2. найденный бинарь запускается с `--version`; в настройках видны статус
   (`●` найден, `○` не найден, `⚠` не запускается) и версия;
3. тот же расширенный `PATH` получает и сам CLI, поэтому npm-обёртки
   `claude`/`opencode` находят `node`.

Пустое поле пути означает автопоиск. Кнопка «Обзор…» позволяет указать
бинарь вручную, «Проверить» — перепроверить один инструмент, «Пересканировать»
— все сразу. Для ненайденного инструмента показывается команда установки.

### Безопасный запуск

По умолчанию агентные CLI запускаются как обычный запрос к модели: без
инструментов и без сохранения сессии (`--no-tools --no-session` у pi/omp,
`--tools "" --no-session-persistence` у Claude Code, `run --pure` у
OpenCode). Выжимка транскрипта — не задача для coding-агента, и она не
должна засорять его историю. Переключатель **«Разрешить инструменты и сессии
агента»** снимает это ограничение.

Промпт передаётся через stdin, а не аргументом командной строки: длинные
транскрипты не упираются в лимит аргумента (128 КиБ на Linux).

**Аргументы** в настройках — дополнительные флаги командной строки, которые
добавляются к запуску как есть, например `--thinking low`. Обычно они не
нужны. **Provider** у Pi и oh-my-pi — внутренний поставщик модели, если нужно
переопределить настроенный в самом CLI.

## Субтитры

Настройки SRT/VTT находятся рядом с выбором форматов: число строк в блоке,
максимальная ширина строки и разбиение по предложениям. Они не влияют на
TXT и MD. CLI принимает те же параметры:

```bash
python cli.py -f audio.wav --format srt --format vtt \
  --subtitle-sentence-split --subtitle-max-lines 2 --subtitle-max-width 64
```

В TUI — команды `/subtitle-split on|off`, `/subtitle-lines 1..4`,
`/subtitle-width 20..100`, а также `/audio-mode auto|off|light|denoise`,
`/llm-file <путь>` (LLM по любому сохранённому транскрипту), `/llm-path`,
`/llm-provider-name`, `/llm-args`, `/llm-tools on|off`; F2 открывает вкладку LLM
с ответами, F9 — сохранённые файлы. Первый Esc во время LLM запрашивает отмену,
не завершая worker; повторный Esc предлагает подтверждённое принудительное завершение.

При наличии таймстампов слов каждый cue получает точные границы; иначе время
распределяется внутри исходного сегмента распознавания. С диаризацией SRT
подписывает говорящего только при его смене (`Спикер №1:`), а VTT добавляет
стандартный `<v Спикер №1>` в каждый cue — в плеере он невидим, но нужен для
атрибуции и стилей.

## Диаризация — кто говорит

| Движок | Особенности |
|---|---|
| **pyannote Community-1** | По умолчанию в обычной Python-сборке, кроме Intel macOS; отдельное окружение устанавливается при первом запуске. Для загрузки модели нужен `HF_TOKEN` и доступ к модели; локальная модель работает без токена. |
| **pyannote 3.1** | Прежний движок в Python-версии; требуется `HF_TOKEN`, доступ к модели и зависимости pyannote.audio 3.1. Выбирается как `pyannote-3.1`. |
| **ONNX** (PyAnnote + WeSpeaker) | Без PyTorch и токена; сохраняет перекрывающуюся речь, кластеризует embeddings. Используется в офлайн-сборках. |
| **NVIDIA Sortformer v2.1** | Сам определяет число говорящих (до четырёх); токен не нужен. Лучше на CUDA, на Apple Silicon работает через MPS с автоматическим откатом на CPU. Модель ~470 МБ скачивается при первом использовании. |

Старое значение `pyannote` в настройках и командах теперь выбирает
Community-1. Офлайн-сборки и Intel macOS по умолчанию
сохраняют ONNX. Автоматическая установка отдельного runtime Community-1 на
Intel macOS недоступна; используйте ONNX либо проверенный совместимый Python
через `GIGAAM_COMMUNITY_PYTHON`. В Rust Liquid Community-1 используется по
умолчанию на Windows и Linux; на других платформах остаётся WeSpeaker.

В Rust Liquid на Windows и Linux модели WeSpeaker и сегментации хранятся в
`models/wespeaker` внутри каталога данных приложения. При смене модели
распознавания программа проверяет контрольные суммы и использует уже
скачанные файлы. Подходящие файлы из старых папок копируются в общую,
оригиналы остаются на месте.

На Windows автоматическая установка ищет совместимый Python через `py` и
`python` в PATH. Если управляемое окружение Community-1 неполное, приложение
установит новое, сохранив старое. Переменная `GIGAAM_COMMUNITY_PYTHON` имеет
приоритет: указанное пользователем окружение не изменяется автоматически, а
при ошибке зависимостей сообщение показывает выбранный интерпретатор.
Community-1 требует `pyannote.audio==4.0.7`, поэтому не указывайте Python,
в котором установлена версия 3.1. Если выбран режим `auto`, проверьте
фактическое устройство в журнале. Часть обработки идёт на CPU даже при CUDA.
В дочернем процессе число потоков по умолчанию не превышает четырёх для каждого
из пулов OpenMP, MKL и OpenBLAS. Явные значения `OMP_NUM_THREADS`,
`MKL_NUM_THREADS` и `OPENBLAS_NUM_THREADS` программа не меняет.


Sortformer в полной macOS-сборке уже включён; из исходников ставится через
`requirements-sortformer.txt` (NeMo 2.7 — версии из Space намеренно не
используются из-за исправленных позже уязвимостей). На Windows Sortformer
работает через ONNX Runtime без NeMo. Для веб-панели соберите расширенный
образ: `INSTALL_SORTFORMER=1 docker compose build gigaam-web`.

```bash
python cli.py --diarize --diarization-backend sortformer -f audio.wav
python cli.py --backend onnx --diarize --diarization-backend onnx -f audio.wav
```

Диаризация всегда получает исходную дорожку (без шумоподавления), поэтому
тембр говорящих и таймкоды не искажаются.

## Подготовка аудио и шумоподавление

Режим `AUDIO_PREPROCESSING_MODE=auto` (по умолчанию) перед распознаванием
измеряет громкость, уровень шума, SNR, клиппинг, тишину, DC-смещение и
спектральные признаки и выбирает одно из действий: ничего не менять,
нормализовать громкость, применить мягкий фильтр FFmpeg или включить
DeepFilterNet для сильного широкополосного шума. Обработанный вариант
проверяется повторно и берётся только если он действительно лучше — без
роста клиппинга, потерь речи и изменения длительности. Паузы не вырезаются.

DeepFilterNet — официальный Rust-бинарь `0.5.6`, который скачивается с
GitHub Releases при первом тяжёлом шуме, проверяется по SHA-256 и хранится в
кэше. Python-пакет DeepFilterNet не нужен. Если сети нет или платформа не
поддерживается, распознавание идёт по исходной дорожке.

```env
AUDIO_PREPROCESSING_MODE=auto   # off | auto | light | denoise
```

```bash
python cli.py --audio-preprocessing off -f studio.wav
```

## Движок распознавания (ASR backend)

| Backend | Где и зачем |
|---|---|
| `auto` | На Apple Silicon — MLX, на macOS Intel — ONNX, на остальных — PyTorch. |
| `mlx` | [gigaam-mlx](https://github.com/aystream/gigaam-mlx), самый быстрый вариант на Mac. |
| `onnx` | ONNX Runtime без PyTorch: старые модели через `onnx-asr`, новые — через отдельный адаптер. Провайдеры: CPU, CUDA, TensorRT, CoreML, DirectML. |
| `pytorch` | Классический движок; CPU, CUDA, Intel XPU, MPS. |

`v4_rnnt` ([GigaAM-v4](https://huggingface.co/ai-sage/GigaAM-v4), русский
и английский) и `multilingual_v2_rnnt`
([GigaAM Multilingual v2](https://huggingface.co/ai-sage/GigaAM-Multilingual-v2),
21 язык) доступны через PyTorch и ONNX. На Apple Silicon режим `auto` предпочитает
MLX для v3 RNNT, v4 RNNT и Multilingual v2 RNNT. В офлайн-режиме при отсутствии
весов MLX он использует доступную локальную модель ONNX.

Для Multilingual v2 в Liquid выберите `multilingual_v2_rnnt` и движок `mlx`.
В терминале выполните `gigaam transcribe запись.wav --model multilingual_v2_rnnt --backend mlx`.
При первом запуске приложение скачает [веса MLX](https://huggingface.co/aystream/GigaAM-Multilingual-v2-mlx)
объёмом около 1,56 ГБ. Liquid и TUI используют их совместно, если выбран один
каталог данных. Язык речи определяется автоматически. Для явного выбора ONNX
укажите `--backend onnx`.

Нативный Rust-интерфейс Windows/Linux использует отдельные ONNX-экспорты.

В Python ONNX используются INT8-энкодеры сторонних экспортов
[guest363 v4](https://huggingface.co/guest363/gigaam-v4-e2e-rnnt-int8-onnx)
и [DonYin multilingual v2](https://huggingface.co/DonYin/gigaam-multilingual-v2-onnx).
Их версии и SHA-256 закреплены в приложении; для multilingual дополнительно
скачивается закреплённый токенизатор из исходного репозитория ai-sage.
Первичная загрузка — около 247 МБ или 804 МБ соответственно. Для автономной
работы нужно заранее скачать все файлы нужной модели; стандартный
офлайн-архив их не содержит. Эти экспорты используют лицензию MIT
(`licenses/GigaAM-MIT.txt`). Только `int8` и пустое значение `ONNX_QUANTIZATION`
допустимы для них. У v4 экспорт не отдаёт времён слов: сохраняются только
границы сегментов; multilingual отдаёт времена токенов. Совместимость реальных
весов и замороженных сборок следует проверять на целевой платформе.
Команды для проверки реальных моделей в изолированном временном кэше и через
собранный portable worker приведены в разделе ASR файла `README_EN.md`.

PyTorch-загрузка использует оригинальные RNN-T веса и форматированный выход
`e2e`: 486 276 070 байт для v4 или 1 574 765 402 байта для multilingual v2,
плюс около 5,4 МБ служебных файлов. Эти репозитории содержат исполняемый код
Transformers; приложение закрепляет версии кода и весов.

```bash
python cli.py --backend auto -f audio.wav
python cli.py --backend onnx --onnx-provider coreml -f audio.wav
```

В портативных сборках Windows/Linux ONNX использует CUDA выбранного
PyTorch-runtime (`cu124`/`cu128`) с откатом на CPU; macOS — CoreML → CPU.
DirectML и TensorRT включаются вручную и только если установленный ONNX
Runtime их предоставляет. Реальная цепочка провайдеров пишется в журнал.

### REST API (совместим с OpenAI)

`python api.py` поднимает сервер с контрактом OpenAI Audio API: клиенты
OpenAI SDK работают, поменяв `base_url` и ключ (печатается при первом старте).
Движок, провайдер и диаризация передаются полями формы (`asr_backend`,
`onnx_provider`, `diarize`, …); список доступных значений — `GET /v1/models`.

```bash
curl http://127.0.0.1:8000/v1/audio/transcriptions -H "Authorization: Bearer $GIGAAM_API_KEY" \
  -F "file=@audio.wav" -F "model=whisper-1" -F "response_format=srt" -F "asr_backend=onnx"
```

```python
from openai import OpenAI
client = OpenAI(base_url="http://127.0.0.1:8000/v1", api_key="gam_...")
print(client.audio.transcriptions.create(model="whisper-1", file=open("audio.wav", "rb")).text)
```

Ключ хранится хэшем в `.api_keys` (путь переопределяется `API_KEYS_FILE`);
сырое значение печатается один раз при первом старте — сохраните его сразу.
Тот же файл ключей использует `/mcp`.

Форматы ответа, стрим, ошибки и расширения — в [docs/API.md](docs/API.md).

> `api.py` — отдельный процесс. В `docker compose` поднимается **веб-панель**
> (`gigaam-web`), которая отдаёт свой интерфейс и `/mcp`, но **не** маршруты
> `/v1/*`. Нужен REST в контейнере — запускайте `api.py` рядом (см. ниже).

### MCP-сервер для агентов

Тот же движок доступен ИИ-агентам по Model Context Protocol: инструменты
`transcribe` (url / путь / base64 → текст, сегменты, говорящие, SRT/VTT),
`summarize` (выжимка, задачи, термины, свой промпт), `list_models`,
`list_llm_providers`, `server_status`; ресурсы `gigaam://models`,
`gigaam://status`; промпты `meeting_notes`, `subtitles_review`.

```bash
claude mcp add gigaam -- gigaam mcp                       # локально, stdio (входит в установку TUI)
claude mcp add --transport http gigaam https://gigaam-site.dubr1k.space/mcp \
  --header "Authorization: Bearer gam_..."                # удалённо: /mcp в api.py и веб-панели
```

Скиллы для агентов (`skills/gigaam`, `skills/gigaam-mcp`) ставятся командой
`gigaam --install-skill`. Клиенты, лимиты, ошибки и деплой за nginx — в
[docs/MCP.md](docs/MCP.md).
Пошаговая локальная настройка Claude Code, Codex, OMP, Pi, OpenCode и Hermes,
включая venv, скиллы и проверку протокола — [локальные harness](docs/LOCAL_HARNESSES.md).

Сравнить движки на своём корпусе:

```bash
python scripts/benchmark_asr_backends.py corpus/asr.json --backend onnx --backend pytorch --output asr-metrics.json
python scripts/benchmark_diarization_backends.py corpus/diarization.json --backend onnx --backend pyannote-community --output diarization-metrics.json
```

### macOS Intel

Для Intel-маков публикуется отдельный офлайн-ассет: `.app` плюс папка
`models`. Сборка без torch и mlx — распознавание, VAD и диаризация целиком
на ONNX Runtime (CoreML/CPU). Нужна macOS 13+. arm64-сборки на Intel не
запускаются: Rosetta работает в обратную сторону.

```bash
python -m pip install -r requirements-macos-x86_64.txt -r requirements-live-macos.txt
bash packaging/build_exe_mac_x86_64.sh
```

### TinyASR (RU / EN / UK, CPU)

Экспериментальная компактная модель `tinyasr-en-ru-uk` для локальных файлов и Live.
Выберите язык речи автоматически или вручную (`ru`, `en`, `uk`).
Автоматический режим использует TinyLID для проверки языка распознанных фрагментов.
Известный язык можно указать вручную — это быстрее и уменьшает риск ложных переключений.
На первый запуск нужны веса TinyASR, Silero VAD и TinyLID (~37,4 МиБ gzip).

Для запуска Python-клиентов из исходников на Windows, macOS или Linux
соберите нативные движки: `python packaging/tinyasr/build.py` (нужен Rust
toolchain). В готовых сборках движки уже присутствуют.
Пример CLI: `gigaam transcribe meeting.wav --model tinyasr-en-ru-uk --language ru`.
Для REST/MCP используется параметр `language`.
TinyASR и TinyLID распространяются на условиях GPLv3,
веса фиксируются по SHA-256. См. [TinyASR](https://github.com/dkaraush/tinyasr)
и [TinyLID](https://github.com/dkaraush/tinylid).
Сборки с этими библиотеками распространяются по GPLv3. Исходные файлы GigaAM GUI остаются под MIT. [Условия распространения и исходники](licenses/TinyASR-distribution.md).

## Где хранятся модели и данные

Все крупные загрузки — PyTorch runtime, GigaAM, ONNX/MLX, pyannote,
Sortformer, NeMo, DeepFilterNet — можно направить на выбранный диск одним
параметром `GIGAAM_DATA_DIR`. Внутри создаются `runtimes` и
`models/{gigaam,huggingface,onnx,torch,nemo,deepfilter}`.

- **PyQt:** Настройки → «Папка данных и моделей…». Портативная сборка
  предлагает выбрать папку до первой загрузки. После смены нужен перезапуск;
  уже скачанные модели не переносятся автоматически.
- **Liquid:** переменная окружения `GIGAAM_DATA_DIR` (например, через
  `launchctl setenv GIGAAM_DATA_DIR /Volumes/Data/GigaAM`); встроенный движок
  читает её так же, как CLI.
- **CLI/GUI:** `python app.py --data-dir /mnt/large/GigaAMData`,
  `python cli.py --data-dir …`.
- **TUI:** `gigaam --data-dir …`.
- **REST API / Web:** задайте `GIGAAM_DATA_DIR` до запуска сервера.

В PyQt строка «Кэш Hugging Face сейчас» показывает, куда программа пишет
файлы Hub в текущем сеансе. Если там остался прежний диск, проверьте
`HF_HUB_CACHE`, `HUGGINGFACE_HUB_CACHE` и `HF_HOME` в окружении и `.env`.
Повторно выберите папку в настройках и ответьте «Да» на вопрос об отдельных
путях. После перезапуска модели, кэши и среды выполнения будут использовать
выбранный диск. Ответ «Нет» сохраняет приоритет отдельных путей. Прежние
настройки работают как раньше. Программа не меняет системные переменные.

Параметр `--data-dir` в PyQt, CLI и TUI перенаправляет загрузки на один запуск.
Относительный путь в TUI отсчитывается от папки, где запущена команда.
Он важнее `GIGAAM_DATA_DIR`, а `GIGAAM_DATA_DIR` важнее сохранённого выбора.
Без принудительного переключения отдельные переменные (`HF_HOME`, `HF_HUB_CACHE`, `HUGGINGFACE_HUB_CACHE`, `TRANSFORMERS_CACHE`,
`PYANNOTE_CACHE`, `TORCH_HOME`, `NEMO_HOME`, `ONNX_MODEL_DIR`, `GIGAAM_RUNTIME_DIR`,
`GIGAAM_CONFIG_DIR`, `GIGAAM_PYTORCH_MODEL_DIR`, `GIGAAM_DEEPFILTER_DIR`)
имеют приоритет, если отдельный компонент нужно положить в другое место.
`ONNX_MODEL_DIR` — корень, а не папка одной модели: распознавание, VAD и
ONNX-модели диаризации скачиваются в свои подпапки `<корень>/<org>--<name>`
(например, `istupakov--gigaam-v3-onnx`); пустая или недокачанная подпапка
дозагружается. Прежняя раскладка — папка одной ASR-модели с `config.json`
внутри — по-прежнему читается, остальные модели тогда берутся из офлайн-набора
или кэша Hugging Face.
Небольшие пользовательские настройки (язык, токены, параметры обработки)
живут в системном config-каталоге и при смене диска не сбрасываются.

## Офлайн-сборки

Архивы `*-offline*` содержат рядом с исполняемым файлом папку `models` с
базовой ONNX-цепочкой: распознавание, VAD и диаризация PyAnnote + WeSpeaker.
Такой сборке не нужны сеть, токен Hugging Face и PyTorch. Распакуйте архив
целиком и запускайте из распакованной папки — модели ищутся рядом. Папка
офлайн-моделей только читается; всё, что скачивается позже (multilingual,
MLX, pyannote, Sortformer), попадает в обычный кэш приложения.

Собрать набор моделей самостоятельно:

```bash
python scripts/build_offline_models.py --output offline/models/hf
```

## Веб-панель в Docker

```bash
cp .env.example .env            # WEB_SECRET, WEB_USERNAME, WEB_PASSWORD
mkdir -p uploads results logs cache
docker compose up -d --build gigaam-web
curl -fsS http://127.0.0.1:8001/health
```

Контейнер слушает **8000**, Compose пробрасывает его на хост как
`127.0.0.1:8001` — reverse proxy настраивайте на 8001. Панель отдаёт и
MCP-эндпойнт `/mcp` (Streamable HTTP): ключ берётся из `API_KEYS_FILE`
(в Compose — `/data/.api_keys`, чтобы переживать пересоздание контейнера) и
печатается один раз в журнале при первом старте:

```bash
docker compose logs gigaam-web | grep -m1 'gam_'
```

Маршрутов `/v1/audio/transcriptions` в этом контейнере нет — это отдельный
сервис `api.py`. Фрагмент nginx для `/mcp` (SSE без буферизации, длинные
таймауты, `client_max_body_size`) — `deploy/nginx-mcp-location.conf`.

`GIGAAM_DATA_DIR` для Compose — путь **на хосте**; внутри контейнера он
монтируется как `/data`. Корневая файловая система контейнера read-only,
поэтому кэши (`HF_HOME`, `TORCH_HOME`, `NEMO_HOME`, `ONNX_MODEL_DIR`,
`GIGAAM_RUNTIME_DIR`) должны оставаться под `/data`.

При обновлении пересобирайте контейнер, но сохраняйте `GIGAAM_DATA_DIR`,
`uploads`, `results` и `logs` — модели и файлы пользователей лежат в этих
томах. Если каталоги создавались от root, дайте UID `1000` права на запись.
`src/` и `web/` монтируются в контейнер только для чтения, поэтому новый код
попадает внутрь без пересборки, а новые зависимости — нет: контейнер, упавший
после обновления с `ModuleNotFoundError`, лечится именно `build`, а не
`restart`. После обновления проверяйте `/health` и журнал:

```bash
docker compose build gigaam-web && docker compose up -d gigaam-web
docker compose ps gigaam-web
docker compose logs --tail=200 gigaam-web
```

В логе не должно быть `Read-only file system` или `VAD недоступен`.
Проверить, что GPU и диаризация в контейнере живы:

```bash
docker compose exec gigaam-web python -c "import torch; print(torch.cuda.is_available())"
docker compose exec gigaam-web python -c "from gigaam.model import GigaAMASR; print(hasattr(GigaAMASR, '_decode'))"
```

Второй вызов должен печатать `True`: без `_decode` ASR не отдаёт пословные
тайминги, и тогда разметка по говорящим схлопывается в одного спикера на весь
блок распознавания. Ревизия GigaAM закреплена в `Dockerfile` и обязана
совпадать с CI.

## Структура репозитория

```text
GigaAMGUI/
├── app.py                 # классический PyQt-клиент
├── cli.py                 # командная строка
├── api.py                 # REST API (FastAPI)
├── src/
│   ├── core/              # распознавание, диаризация, субтитры
│   ├── services/          # общий слой: транскрипция, LLM, реестр CLI (cli_tools.py)
│   ├── gui/               # PyQt-миксины
│   ├── live/              # захват и live-сессии
│   └── utils/             # ffmpeg, подготовка аудио, HTTP-клиент LLM
├── macos/GigaAMLiquid/    # нативный Swift-клиент для macOS
├── tui/                   # Ratatui-клиент
├── web/                   # веб-панель
├── packaging/             # PyInstaller-спеки и скрипты сборки
├── tests/
└── docs/                  # CHANGELOG, release notes, инструкции
```

Для разработчиков: правила проекта — в [AGENTS.md](AGENTS.md); список
изменений — в [docs/CHANGELOG.md](docs/CHANGELOG.md).

## Благодарности

- [SaluteDevices / GigaAM](https://github.com/salute-developers/GigaAM) и
  [GigaAM-v3 на Hugging Face](https://huggingface.co/ai-sage/GigaAM-v3)
- [aystream / gigaam-mlx](https://github.com/aystream/gigaam-mlx) — MLX-порт
  для Apple Silicon
- [istupakov / onnx-asr](https://github.com/istupakov/onnx-asr) — лёгкое
  кроссплатформенное распознавание на ONNX
- [NVIDIA Streaming Sortformer v2.1](https://huggingface.co/nvidia/diar_streaming_sortformer_4spk-v2.1)
  и [Scrybl / ONNX-экспорт](https://huggingface.co/Scrybl/diar_streaming_sortformer_4spk-v2.1)
- [parakeet-rs](https://github.com/altunenes/parakeet-rs) — MIT, референс
  потокового Sortformer на ONNX
- [DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) — MIT,
  нейросетевое шумоподавление
- [oh-my-pi](https://github.com/can1357/oh-my-pi) — MIT, цветовые палитры
  терминального интерфейса (`tui/themes/`)
