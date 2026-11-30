const safeDownloadErrors = new Set([
  "Не удалось подготовить запрос к локальному API.",
  "Не удалось подключиться к локальному API по адресу 127.0.0.1:8000.",
  "Время ожидания локального API истекло.",
  "Доступ к схеме локального API запрещён.",
  "Локальный API не вернул схему OpenAPI.",
  "Локальный API перенаправил запрос. Перенаправления запрещены.",
  "Схема OpenAPI превышает 4 МиБ.",
  "Не удалось прочитать ответ локального API.",
  "Локальный API вернул некорректный JSON.",
  "Ответ локального API не является схемой OpenAPI.",
  "Не удалось открыть диалог сохранения.",
  "Не удалось использовать выбранный путь для сохранения.",
  "Не удалось сохранить файл. Проверьте права доступа и свободное место.",
  "Файл уже существует. Выберите новое имя, чтобы не перезаписать его.",
]);

// Offline guidance derived from docs/API.md. The Python API is installed and run separately.
const sections = [
  {
    title: "Быстрый старт",
    blocks: [
      ["p", "Это справка для отдельного Python-сервера GigaAM (FastAPI). Rust Liquid не запускает API-сервер. Справка доступна без сети; для запросов и скачивания OpenAPI сервер должен быть запущен отдельно."],
      ["h3", "Запустите сервер"],
      ["p", "Установите Python-версию GigaAM с её зависимостями отдельно. В терминале из каталога репозитория выполните:"],
      ["code", "Запуск Python API", "python api.py\n\n# Или явно указать адрес и порт:\nuvicorn api:app --host 127.0.0.1 --port 8000"],
      ["p", "По умолчанию сервер доступен на http://127.0.0.1:8000. Скачивание OpenAPI в этом приложении обращается только к этому адресу; другой адрес или порт здесь не поддерживается."],
      ["h3", "Сохраните ключ и отправьте запрос"],
      ["p", "Если файла ключей ещё нет, сервер создаст ключ и один раз выведет его в консоль. Сохраните его в безопасном месте: в .api_keys хранится только хэш. Если ключ уже создан, используйте ранее сохранённый ключ."],
      ["p", "Маршруты /v1/* требуют Authorization: Bearer <ключ> или X-API-Key. Не публикуйте ключ в примерах и не передавайте его другим. Для примеров в этой справке задайте GIGAAM_API_KEY в окружении текущего терминала."],
      ["p", "Кнопка «Примеры» содержит готовые запросы. /health, /docs и /openapi.json не требуют ключа; интерактивная документация сервера доступна по адресу http://127.0.0.1:8000/docs."],
    ],
  },
  {
    title: "Эндпоинты",
    blocks: [
      ["p", "Адреса ниже относятся к отдельно запущенному Python API, а не к Rust Liquid. Маршруты /v1/* требуют API-ключ."],
      ["list", [
        "POST /v1/audio/transcriptions — распознавание одного файла в multipart/form-data. Поля file и model обязательны.",
        "GET /v1/models — список моделей и сведения о доступных серверу движках и провайдерах.",
        "GET /v1/models/{id} — информация о модели по идентификатору или алиасу.",
        "GET /health — состояние Python-сервера и модели; ключ не нужен.",
        "GET /openapi.json — схема запущенного сервера; GET /docs — его интерактивная документация. Ключ для этих маршрутов не нужен.",
      ]],
      ["p", "Алиасы whisper-1, gpt-4o-transcribe, gpt-4o-mini-transcribe и gigaam указывают на v3_e2e_rnnt, которая распознаёт русскую речь. Для других языков в документации указаны multilingual_ctc и multilingual_large_ctc."],
      ["p", "POST /v1/audio/translations не поддерживается; маршрутов /v1/audio/speech и Realtime API нет."],
    ],
  },
  {
    title: "Параметры",
    blocks: [
      ["p", "POST /v1/audio/transcriptions принимает multipart/form-data. Один запрос содержит один файл."],
      ["list", [
        "file и model — обязательные файл и идентификатор модели или алиас. По умолчанию лимит файла — 2 ГБ (MAX_FILE_SIZE на сервере).",
        "response_format — json (по умолчанию), text, srt, vtt, verbose_json или diarized_json.",
        "diarize=true включает диаризацию; diarized_json включает её автоматически. diarization_backend: pyannote, sortformer или onnx. Для pyannote серверу нужен HF_TOKEN.",
        "num_speakers — целое число от 1 для pyannote или onnx; с sortformer не поддерживается.",
        "asr_backend — auto, pytorch, onnx или mlx; onnx_provider — auto, cpu, cuda, tensorrt, coreml или directml.",
        "audio_preprocessing — off, auto, light или denoise. Для verbose_json можно указать timestamp_granularities[]: segment и/или word.",
        "stream=true поддерживается только для json и verbose_json. События содержат прогресс, но текстовые дельты приходят после распознавания всего файла.",
      ]],
      ["p", "language, prompt и temperature принимаются для совместимости, но не влияют на распознавание. language возвращается в verbose_json. Полный перечень и ограничения — в docs/API.md репозитория Python-версии."],
    ],
  },
  {
    title: "Примеры",
    blocks: [
      ["p", "Сначала запустите отдельный Python API на 127.0.0.1:8000 и задайте GIGAAM_API_KEY в окружении терминала. Примеры не запускают сервер и не создают ключ."],
      ["h3", "Python"],
      ["p", "Установите клиент командой python -m pip install openai. В каталоге с файлом speech.wav выполните Python-скрипт:"],
      ["code", "Пример Python", [
        "import os",
        "from openai import OpenAI",
        "",
        "client = OpenAI(base_url=\"http://127.0.0.1:8000/v1\", api_key=os.environ[\"GIGAAM_API_KEY\"])",
        "with open(\"speech.wav\", \"rb\") as audio:",
        "    result = client.audio.transcriptions.create(model=\"whisper-1\", file=audio)",
        "print(result.text)",
      ].join("\n")],
      ["h3", "cURL (sh / bash)"],
      ["code", "Пример cURL", [
        "curl http://127.0.0.1:8000/v1/audio/transcriptions \\",
        "  -H \"Authorization: Bearer $GIGAAM_API_KEY\" \\",
        "  -F \"file=@speech.wav\" \\",
        "  -F \"model=whisper-1\"",
      ].join("\n")],
      ["p", "В Windows PowerShell используйте curl.exe и переменную $env:GIGAAM_API_KEY либо Python-пример выше."],
    ],
  },
  {
    title: "Форматы ответов",
    blocks: [
      ["list", [
        "json — объект с text и usage.seconds; используется по умолчанию.",
        "text — обычный текст; srt и vtt — субтитры с временными метками.",
        "verbose_json — текст, длительность и сегменты. words появляется при запросе word и содержит данные только для движков с пословными таймингами.",
        "diarized_json — текст и сегменты с метками говорящих; диаризация включается автоматически.",
      ]],
      ["h3", "Ошибки"],
      ["p", "Ошибки возвращаются в формате {\"error\": {\"message\": \"...\", \"type\": \"...\", \"param\": null, \"code\": \"...\"}}. Например: 401 — неверный или отсутствующий ключ; 404 — неизвестная модель; 413 — файл превышает лимит; 429 — превышен лимит запросов; 503 — модель или диаризация недоступны."],
      ["p", "При stream=true ответ — события SSE. Ошибка после начала потока передаётся событием error, даже если HTTP-статус уже 200."],
    ],
  },
];

function makeElement(tag, text, className) {
  const element = document.createElement(tag);
  if (text !== undefined) element.textContent = text;
  if (className) element.className = className;
  return element;
}

function renderBlocks(blocks) {
  return blocks.map(([kind, value, content]) => {
    if (kind === "list") {
      const list = makeElement("ul");
      list.append(...value.map((item) => makeElement("li", item)));
      return list;
    }
    if (kind === "code") {
      const pre = makeElement("pre");
      pre.tabIndex = 0;
      pre.setAttribute("role", "region");
      pre.setAttribute("aria-label", value);
      pre.append(makeElement("code", content));
      return pre;
    }
    return makeElement(kind, value);
  });
}

export function setupApiDocumentation(showToast) {
  const page = document.querySelector('[data-page="api"]');
  const grid = page?.querySelector(".api-grid");
  const list = page?.querySelector(".documentation-list");
  const openButton = page?.querySelector("#open-api-docs");
  const buttons = list ? Array.from(list.querySelectorAll("button")) : [];
  if (!grid || !list || !openButton || buttons.length !== 6) {
    showToast("Не удалось подготовить справку API. Перезапустите приложение.");
    return;
  }

  const note = makeElement("p", "Справка доступна офлайн. OpenAPI можно скачать только с отдельно запущенного Python API на 127.0.0.1:8000. При сохранении выберите новое имя: существующие файлы не перезаписываются.", "muted api-docs-note");
  note.id = "api-docs-note";
  const status = makeElement("p", "", "muted api-docs-status");
  status.id = "api-docs-status";
  status.setAttribute("role", "status");
  status.setAttribute("aria-live", "polite");
  list.after(note, status);

  function report(message) {
    // The shared toast is already a live region; keep the persistent text without announcing it twice.
    status.setAttribute("aria-live", "off");
    status.textContent = message;
    showToast(message);
  }

  const panel = makeElement("article", undefined, "card api-documentation");
  panel.id = "api-documentation";
  panel.hidden = true;
  panel.setAttribute("aria-labelledby", "api-documentation-title");
  const header = makeElement("div", undefined, "card-title-row");
  const title = makeElement("h2");
  title.id = "api-documentation-title";
  title.tabIndex = -1;
  const close = makeElement("button", "Закрыть справку", "button");
  close.type = "button";
  header.append(title, close);
  const content = makeElement("div", undefined, "api-documentation-content");
  const source = makeElement("p", "Справка составлена по docs/API.md Python-версии GigaAM.", "muted api-documentation-source");
  panel.append(header, content, source);
  grid.after(panel);

  const sectionButtons = buttons.slice(0, sections.length);
  const download = buttons[sections.length];
  download.setAttribute("aria-describedby", "api-docs-note api-docs-status");
  for (const button of [openButton, ...sectionButtons]) {
    button.setAttribute("aria-controls", panel.id);
    button.setAttribute("aria-expanded", "false");
  }

  let opener = openButton;
  function openSection(index, trigger) {
    const section = sections[index];
    opener = trigger;
    title.textContent = section.title;
    content.replaceChildren(...renderBlocks(section.blocks));
    panel.hidden = false;
    openButton.setAttribute("aria-expanded", "true");
    sectionButtons.forEach((button, buttonIndex) => {
      button.setAttribute("aria-expanded", String(buttonIndex === index));
    });
    title.focus();
  }
  function closeSection() {
    panel.hidden = true;
    for (const button of [openButton, ...sectionButtons]) button.setAttribute("aria-expanded", "false");
    opener.focus();
  }
  openButton.addEventListener("click", () => openSection(0, openButton));
  sectionButtons.forEach((button, index) => button.addEventListener("click", () => openSection(index, button)));
  close.addEventListener("click", closeSection);
  panel.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
      event.preventDefault();
      closeSection();
    }
  });

  let downloadPending = false;

  download.addEventListener("click", async () => {
    if (downloadPending) return;
    const tauri = window.__TAURI__;
    if (!tauri?.core?.invoke) {
      report("Скачать OpenAPI можно только в настольном приложении.");
      return;
    }
    downloadPending = true;
    download.setAttribute("aria-disabled", "true");
    download.setAttribute("aria-busy", "true");
    status.setAttribute("aria-live", "polite");
    status.textContent = "Загрузка и сохранение OpenAPI…";
    try {
      const saved = await tauri.core.invoke("api_schema_download");
      if (saved === false) {
        status.textContent = "Сохранение OpenAPI отменено.";
        return;
      }
      if (saved !== true) throw new Error("Invalid download result");
      report("OpenAPI сохранена.");
    } catch (error) {
      const reason = typeof error === "string" ? error : error?.message;
      const message = safeDownloadErrors.has(reason)
        ? reason
        : "Не удалось скачать OpenAPI. Проверьте, что отдельный Python API работает на 127.0.0.1:8000 и отдаёт /openapi.json, а также проверьте права на сохранение. Повторите попытку.";
      report(message);
    } finally {
      downloadPending = false;
      download.removeAttribute("aria-disabled");
      download.removeAttribute("aria-busy");
    }
  });
}
