export const TRANSCRIPT_SCALE_STEPS = Object.freeze([85, 100, 115, 125, 150, 175, 200]);
export const DEFAULT_TRANSCRIPT_SCALE = 100;
export const SETTINGS_STORAGE_KEY = "gigaam-desktop-settings-v1";
export const NARROW_BREAKPOINT_PX = 960;

export const READING_STRINGS = Object.freeze({
  ru: Object.freeze({
    langPill: "RU",
    langToggleLabel: "Переключить язык интерфейса (RU / EN)",
    scaleGlyph: "Аа",
    scaleTitle: "Размер текста",
    scaleButtonLabel: (scale) => `Размер текста стенограммы (${scale}%)`,
    scaleDialogLabel: "Размер текста стенограммы",
    scaleStepperLabel: "Изменить масштаб текста",
    scalePresetsLabel: "Выбор размера текста",
    scaleDecreaseLabel: "Уменьшить текст (Ctrl+-)",
    scaleIncreaseLabel: "Увеличить текст (Ctrl++)",
    scaleResetLabel: "Сбросить размер текста на 100% (Ctrl+0)",
    scaleResetShort: "100%",
    resultTitle: "Результат",
    podcastLabel: "Подкаст / интервью",
    podcastHelp: "Добавьте хотя бы две дорожки с общим стартом, по одной на участника. Номера спикеров идут по порядку файлов. Получится одна расшифровка без диаризации.",
    podcastStatus: (count) => `Дорожек: ${count}. Общей аудиозаписи нет.`,
    navigation: { processing: "Обработка", result: "Результат", history: "Журнал", settings: "Настройки" },
    sidebar: "Навигация", sections: "Разделы приложения", toolbar: "Панель инструментов",
    subtitle: "Транскрибация аудио и видео", footer: "Локально. Быстро. Точно.",
    search: "Поиск разделов...", openSearch: "Открыть поиск", appearance: "Изменить вид",
    languages: "Языки распознанных фрагментов TinyASR",
    speakers: { known: "[SPEAKER_n] — предполагаемый говорящий", unknown: "[SPEAKER_UNKNOWN] — говорящий не определён", overlap: "[SPEAKER_OVERLAP] — возможное наложение речи" },
    speakerLegend: (labels, known) => `Метки приблизительны: ${labels}.${known ? " Номера говорящих относятся к одному файлу." : ""}`,
    resultDetailsButton: "Сведения",
    resultDetailsLabel: "Сведения о файле и параметрах",
    resultDetailsTitle: "Сведения о файле",
    resultEmptyStatus: "Текущая сессия не содержит готовых транскрипций.",
    resultFilesSummary: (count) => (count === 1 ? "1 файл" : `Файлов: ${count}`),
    resultProcessedStatus: (count) => `Обработано файлов: ${count}`,
    resultDetailsFormats: "Форматы",
    resultDetailsOutputs: "Сохранённые файлы",
    resultDetailsLanguages: "Языки",
    resultDetailsSpeakers: "Спикеры",
    resultDetailsSpeakersPresent: "Разделение говорящих выполнено",
    resultDetailsEmptyHint: "После завершения обработки здесь появятся сведения о файлах и параметрах.",
    copyButton: "Копировать",
    copyResultLabel: "Копировать текст результата",
    copyLiveLabel: "Копировать текст Live",
    llmButton: "LLM",
    llmResultLabel: "Открыть результат в LLM",
    llmLiveLabel: "Открыть текст Live в LLM",
    liveTranscriptHeading: "Стенограмма Live",
    livePlaceholder: "Нажмите «Начать», чтобы видеть распознанную речь в реальном времени.",
    liveParamsButton: "Параметры",
    liveParamsShowLabel: "Показать параметры Live",
    liveParamsHideLabel: "Скрыть параметры Live",
    liveRecordingButton: "Файл",
    liveRecordingLabel: "Параметры записи в файл",
    liveRecordingTitle: "Запись в файл",
    liveRecordingHint: "Необязательно: моно WAV сохраняется под новым именем без перезаписи.",
    sidebarCollapseLabel: "Свернуть боковую панель",
    sidebarExpandLabel: "Показать боковую панель",
    settingsScaleLabel: "Размер текста стенограммы",
  }),
  en: Object.freeze({
    langPill: "EN",
    langToggleLabel: "Switch interface language (RU / EN)",
    scaleGlyph: "Aa",
    scaleTitle: "Text size",
    scaleButtonLabel: (scale) => `Transcript text size (${scale}%)`,
    scaleDialogLabel: "Transcript text size",
    scaleStepperLabel: "Adjust transcript text scale",
    scalePresetsLabel: "Transcript text size presets",
    scaleDecreaseLabel: "Decrease text size (Ctrl+-)",
    scaleIncreaseLabel: "Increase text size (Ctrl++)",
    scaleResetLabel: "Reset text size to 100% (Ctrl+0)",
    scaleResetShort: "100%",
    resultTitle: "Result",
    podcastLabel: "Podcast / interview",
    podcastHelp: "Add at least two tracks with the same start time, one per participant. File order sets the speaker numbers. You get one transcript without diarization.",
    podcastStatus: (count) => `Tracks: ${count}. No mixed recording.`,
    navigation: { processing: "Processing", result: "Result", history: "History", settings: "Settings" },
    sidebar: "Navigation", sections: "App sections", toolbar: "Toolbar",
    subtitle: "Audio and video transcription", footer: "Local. Fast. Accurate.",
    search: "Search sections...", openSearch: "Open search", appearance: "Change appearance",
    languages: "Languages detected by TinyASR",
    speakers: { known: "[SPEAKER_n] is the likely speaker", unknown: "[SPEAKER_UNKNOWN] is an unidentified speaker", overlap: "[SPEAKER_OVERLAP] indicates possible overlapping speech" },
    speakerLegend: (labels, known) => `Speaker labels are estimates: ${labels}.${known ? " Speaker numbers are specific to each file." : ""}`,
    resultDetailsButton: "Details",
    resultDetailsLabel: "File details and parameters",
    resultDetailsTitle: "File details",
    resultEmptyStatus: "No completed transcripts in this session.",
    resultFilesSummary: (count) => (count === 1 ? "1 file" : `${count} files`),
    resultProcessedStatus: (count) => `Files processed: ${count}`,
    resultDetailsFormats: "Formats",
    resultDetailsOutputs: "Saved files",
    resultDetailsLanguages: "Languages",
    resultDetailsSpeakers: "Speakers",
    resultDetailsSpeakersPresent: "Speaker diarization applied",
    resultDetailsEmptyHint: "File metadata and export details will appear here after processing.",
    copyButton: "Copy",
    copyResultLabel: "Copy transcript text",
    copyLiveLabel: "Copy live transcript text",
    llmButton: "LLM",
    llmResultLabel: "Open transcript in LLM",
    llmLiveLabel: "Open live transcript in LLM",
    liveTranscriptHeading: "Live transcript",
    livePlaceholder: "Click Start to see recognized speech in real time.",
    liveParamsButton: "Parameters",
    liveParamsShowLabel: "Show Live parameters",
    liveParamsHideLabel: "Hide Live parameters",
    liveRecordingButton: "File",
    liveRecordingLabel: "Recording file options",
    liveRecordingTitle: "Save to file",
    liveRecordingHint: "Optional: mono WAV is saved under a new name without overwriting.",
    sidebarCollapseLabel: "Collapse sidebar",
    sidebarExpandLabel: "Expand sidebar",
    settingsScaleLabel: "Transcript text size",
  }),
});

export function getReadingStrings(language = "ru") {
  return String(language || "").toLowerCase().startsWith("en")
    ? READING_STRINGS.en
    : READING_STRINGS.ru;
}

export function normalizeTranscriptScale(value) {
  const numeric = typeof value === "number" ? value : Number(value);
  if (!Number.isFinite(numeric)) return DEFAULT_TRANSCRIPT_SCALE;
  let best = TRANSCRIPT_SCALE_STEPS[0];
  let bestDistance = Math.abs(numeric - best);
  for (const step of TRANSCRIPT_SCALE_STEPS) {
    const distance = Math.abs(numeric - step);
    if (distance < bestDistance) {
      best = step;
      bestDistance = distance;
    }
  }
  return best;
}

export function stepTranscriptScale(current, delta) {
  const normalized = normalizeTranscriptScale(current);
  const index = TRANSCRIPT_SCALE_STEPS.indexOf(normalized);
  const direction = delta > 0 ? 1 : delta < 0 ? -1 : 0;
  const nextIndex = Math.max(0, Math.min(TRANSCRIPT_SCALE_STEPS.length - 1, index + direction));
  return TRANSCRIPT_SCALE_STEPS[nextIndex];
}

export function resetTranscriptScale() {
  return DEFAULT_TRANSCRIPT_SCALE;
}

export function createTranscriptScaleStore(options = {}) {
  const storageKey = options.storageKey || SETTINGS_STORAGE_KEY;
  const sharedSettings = options.settings && typeof options.settings === "object" ? options.settings : null;
  const saveSharedSettings = typeof options.saveSettings === "function" ? options.saveSettings : null;

  let storage = null;
  if (!sharedSettings) {
    try {
      storage = Object.hasOwn(options, "storage") ? options.storage : globalThis.localStorage;
    } catch {
      storage = null;
    }
  }

  function readSavedObject() {
    if (!storage) return {};
    try {
      const raw = storage.getItem(storageKey);
      if (!raw) return {};
      const parsed = JSON.parse(raw);
      return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : {};
    } catch {
      return {};
    }
  }

  let scale = sharedSettings
    ? normalizeTranscriptScale(sharedSettings.transcript_scale_percent)
    : normalizeTranscriptScale(readSavedObject().transcript_scale_percent);

  if (sharedSettings) {
    sharedSettings.transcript_scale_percent = scale;
  }

  function persist(nextScale) {
    if (sharedSettings) {
      sharedSettings.transcript_scale_percent = nextScale;
      if (saveSharedSettings) saveSharedSettings();
      return;
    }
    if (!storage) return;
    try {
      const existing = readSavedObject();
      const { hfToken: _secret, ...safeExisting } = existing;
      storage.setItem(storageKey, JSON.stringify({
        ...safeExisting,
        transcript_scale_percent: nextScale,
      }));
    } catch {
      // Игнорируем ошибку хранилища: масштаб всё равно применяется в текущем окне.
    }
  }

  return {
    getScale() {
      return scale;
    },
    setScale(value, { persist: shouldPersist = true } = {}) {
      scale = normalizeTranscriptScale(value);
      if (shouldPersist) persist(scale);
      else if (sharedSettings) sharedSettings.transcript_scale_percent = scale;
      return scale;
    },
    step(delta) {
      return this.setScale(stepTranscriptScale(scale, delta));
    },
    reset() {
      return this.setScale(DEFAULT_TRANSCRIPT_SCALE);
    },
  };
}

function createTextNode(doc, text) {
  if (typeof doc?.createTextNode === "function") return doc.createTextNode(text);
  return text;
}

/**
 * Разбивает текст транскрипции на встроенные абзацные узлы с точным сохранением
 * переносов строк, чтобы textContent и копирование оставались побайтно прежними,
 * а при изменении кегля можно было удерживать верхний видимый абзац.
 */
export function renderTranscriptParagraphs(container, text, doc = container?.ownerDocument || globalThis.document) {
  if (!container) return;
  const source = typeof text === "string" ? text : "";
  if (!source) {
    if (typeof container.replaceChildren === "function") container.replaceChildren();
    else container.textContent = "";
    return;
  }

  const nodes = [];
  let paragraphIndex = 0;
  for (const part of source.split(/(\r?\n+)/)) {
    if (!part) continue;
    if (/^\r?\n+$/.test(part)) {
      nodes.push(createTextNode(doc, part));
    } else {
      const span = doc.createElement("span");
      span.className = "transcript-paragraph";
      span.setAttribute?.("data-paragraph-index", String(paragraphIndex));
      if (span.dataset) span.dataset.paragraphIndex = String(paragraphIndex);
      span.textContent = part;
      nodes.push(span);
      paragraphIndex += 1;
    }
  }

  if (typeof container.replaceChildren === "function") {
    container.replaceChildren(...nodes);
  } else {
    container.textContent = source;
  }
}

export function appendTranscriptText(container, chunk, doc = container?.ownerDocument || globalThis.document) {
  if (!container || typeof chunk !== "string" || !chunk) return;
  if (typeof container.append !== "function" || typeof doc?.createElement !== "function") {
    container.textContent = (container.textContent || "") + chunk;
    return;
  }

  let paragraphIndex = typeof container.querySelectorAll === "function"
    ? container.querySelectorAll(".transcript-paragraph").length
    : 0;

  const parts = chunk.split(/(\r?\n+)/);
  for (const part of parts) {
    if (!part) continue;
    if (/^\r?\n+$/.test(part)) {
      container.append(createTextNode(doc, part));
      continue;
    }
    const last = container.lastChild ?? (Array.isArray(container.children) ? container.children.at(-1) : null);
    if (last && last.className === "transcript-paragraph" && last.nodeType !== 3) {
      last.textContent = (last.textContent || "") + part;
    } else {
      const span = doc.createElement("span");
      span.className = "transcript-paragraph";
      span.setAttribute?.("data-paragraph-index", String(paragraphIndex));
      if (span.dataset) span.dataset.paragraphIndex = String(paragraphIndex);
      span.textContent = part;
      container.append(span);
      paragraphIndex += 1;
    }
  }
}

function viewportTopOf(scroller) {
  const tag = String(scroller?.tagName || "").toUpperCase();
  if (tag === "HTML" || tag === "BODY") return 0;
  return scroller.getBoundingClientRect().top;
}

export function captureScrollAnchor(scroller, paragraphs) {
  if (!scroller || typeof scroller.getBoundingClientRect !== "function") return null;
  const list = Array.from(paragraphs || []);
  if (!list.length) return null;

  const containerTop = viewportTopOf(scroller);
  let anchorElement = list[list.length - 1];
  let anchorIndex = list.length - 1;
  let anchorRect = null;

  for (let index = 0; index < list.length; index += 1) {
    const item = list[index];
    if (typeof item?.getBoundingClientRect !== "function") continue;
    const rect = item.getBoundingClientRect();
    if (rect.bottom > containerTop + 1) {
      anchorElement = item;
      anchorIndex = index;
      anchorRect = rect;
      break;
    }
  }

  if (!anchorRect && typeof anchorElement?.getBoundingClientRect === "function") {
    anchorRect = anchorElement.getBoundingClientRect();
  }
  if (!anchorRect) return null;

  const offsetTop = anchorRect.top - containerTop;
  const height = Number.isFinite(anchorRect.height) ? anchorRect.height : Math.max(0, anchorRect.bottom - anchorRect.top);
  const ratio = offsetTop < 0 && height > 0 ? Math.min(1, (-offsetTop) / height) : null;

  return {
    element: anchorElement,
    index: anchorIndex,
    offsetTop,
    height,
    ratio,
  };
}

export function restoreScrollAnchor(scroller, anchor) {
  if (!scroller || !anchor?.element) return null;
  if (typeof scroller.getBoundingClientRect !== "function" || typeof anchor.element.getBoundingClientRect !== "function") {
    return null;
  }

  const containerTop = viewportTopOf(scroller);
  const newRect = anchor.element.getBoundingClientRect();
  const newHeight = Number.isFinite(newRect.height) ? newRect.height : Math.max(0, newRect.bottom - newRect.top);
  const desiredOffset = anchor.ratio !== null && newHeight > 0
    ? -anchor.ratio * newHeight
    : anchor.offsetTop;
  const currentOffset = newRect.top - containerTop;
  const delta = currentOffset - desiredOffset;

  const currentScrollTop = Number.isFinite(scroller.scrollTop) ? scroller.scrollTop : 0;
  let nextScrollTop = Math.max(0, currentScrollTop + delta);
  if (Number.isFinite(scroller.scrollHeight) && Number.isFinite(scroller.clientHeight)) {
    const maxScroll = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
    nextScrollTop = Math.min(nextScrollTop, maxScroll);
  }
  scroller.scrollTop = nextScrollTop;

  return {
    index: anchor.index,
    delta,
    scrollTop: nextScrollTop,
  };
}

export function matchScaleShortcut(event) {
  if (!event || event.defaultPrevented || event.altKey) return null;
  if (!(event.ctrlKey || event.metaKey)) return null;
  const key = event.key || "";
  const code = event.code || "";
  if (key === "+" || key === "=" || code === "Equal" || code === "NumpadAdd") return "increase";
  if (key === "-" || key === "_" || code === "Minus" || code === "NumpadSubtract") return "decrease";
  if (key === "0" || code === "Digit0" || code === "Numpad0") return "reset";
  return null;
}

function basenameOf(path) {
  return String(path || "").split(/[\\/]/).pop() || "";
}

export function setupReading({
  document: doc = globalThis.document,
  window: win = globalThis.window,
  storage,
  settings,
  saveSettings,
  onLanguageChange,
} = {}) {
  const store = createTranscriptScaleStore({ storage, settings, saveSettings });
  let language = settings?.language || doc?.documentElement?.lang || "ru";
  let lastResult = null;
  let narrowViewport = false;
  let userSidebarOverride = null;
  let userLiveParamsOverride = null;
  let sidebarCollapsed = false;
  let liveParamsCollapsed = false;
  const cleanups = [];

  function listen(target, type, handler, options) {
    if (!target || typeof target.addEventListener !== "function") return;
    target.addEventListener(type, handler, options);
    cleanups.push(() => target.removeEventListener?.(type, handler, options));
  }

  function query(selector, root = doc) {
    return root && typeof root.querySelector === "function" ? root.querySelector(selector) : null;
  }

  function queryAll(selector, root = doc) {
    return root && typeof root.querySelectorAll === "function" ? Array.from(root.querySelectorAll(selector)) : [];
  }

  const popoverPairs = [
    { trigger: query("#result-text-scale-btn"), popover: query("#result-text-scale-popover") },
    { trigger: query("#live-text-scale-btn"), popover: query("#live-text-scale-popover") },
    { trigger: query("#result-details-btn"), popover: query("#result-details-popover") },
    { trigger: query("#live-recording-btn"), popover: query("#live-recording-popover") },
  ].filter((pair) => pair.trigger && pair.popover);

  function closePopovers(exceptPopover = null, restoreFocusFor = null) {
    for (const pair of popoverPairs) {
      if (pair.popover === exceptPopover) continue;
      const wasOpen = !pair.popover.hidden;
      pair.popover.hidden = true;
      pair.trigger.setAttribute?.("aria-expanded", "false");
      if (wasOpen && restoreFocusFor && pair.popover === restoreFocusFor) {
        pair.trigger.focus?.();
      }
    }
  }

  function togglePopover(pair) {
    const opening = Boolean(pair.popover.hidden);
    closePopovers(opening ? pair.popover : null);
    pair.popover.hidden = !opening;
    pair.trigger.setAttribute?.("aria-expanded", String(opening));
  }

  function resolveScrollContainer(primary) {
    if (primary && Number.isFinite(primary.scrollHeight) && Number.isFinite(primary.clientHeight) && primary.scrollHeight > primary.clientHeight) {
      return primary;
    }
    const mainScroll = query(".main-scroll");
    if (mainScroll && Number.isFinite(mainScroll.scrollHeight) && Number.isFinite(mainScroll.clientHeight) && mainScroll.scrollHeight > mainScroll.clientHeight) {
      return mainScroll;
    }
    const rootScroller = doc?.scrollingElement;
    if (rootScroller && Number.isFinite(rootScroller.scrollHeight) && Number.isFinite(rootScroller.clientHeight) && rootScroller.scrollHeight > rootScroller.clientHeight) {
      return rootScroller;
    }
    return primary || mainScroll || rootScroller || null;
  }

  function activeReadingSurface() {
    const resultPage = query('[data-page="result"]');
    const livePage = query('[data-page="live"]');
    if (resultPage && !resultPage.hidden) {
      const scroller = resolveScrollContainer(query("#result-content"));
      return {
        page: "result",
        scroller,
        paragraphs: queryAll("#result-content .transcript-paragraph"),
      };
    }
    if (livePage && !livePage.hidden) {
      const scroller = resolveScrollContainer(query("#live-transcript-scroll") || query("#live-text"));
      return {
        page: "live",
        scroller,
        paragraphs: queryAll("#live-text .transcript-paragraph"),
      };
    }
    if (!resultPage && !livePage) {
      const scroller = resolveScrollContainer(query("#result-content") || query("#live-transcript-scroll") || query("#live-text"));
      const paragraphs = queryAll(".transcript-paragraph");
      return { page: "standalone", scroller, paragraphs };
    }
    return null;
  }

  function applyScaleStyleOnly(scale) {
    const root = doc?.documentElement;
    if (!root) return;
    const factor = String(scale / 100);
    if (root.style && typeof root.style.setProperty === "function") {
      root.style.setProperty("--transcript-scale", factor);
    } else if (root.style) {
      root.style["--transcript-scale"] = factor;
    }
    if (root.dataset) root.dataset.transcriptScale = String(scale);
    else root.setAttribute?.("data-transcript-scale", String(scale));
  }

  function syncScaleControls(scale) {
    const strings = getReadingStrings(language);
    const label = strings.scaleButtonLabel(scale);
    for (const trigger of queryAll("[data-scale-trigger]")) {
      trigger.setAttribute?.("aria-label", label);
      trigger.setAttribute?.("title", label);
      const glyph = query(".scale-glyph", trigger);
      if (glyph) glyph.textContent = strings.scaleGlyph;
      const badge = query("[data-scale-badge]", trigger);
      if (badge) badge.textContent = `${scale}%`;
    }
    for (const current of queryAll("[data-scale-current]")) {
      current.textContent = `${scale}%`;
    }
    for (const option of queryAll("[data-scale-value]")) {
      const value = Number(option.dataset?.scaleValue ?? option.getAttribute?.("data-scale-value"));
      const selected = value === scale;
      option.classList?.toggle("active", selected);
      option.setAttribute?.("aria-pressed", String(selected));
    }
    for (const button of queryAll('[data-scale-action="decrease"]')) {
      button.disabled = scale <= TRANSCRIPT_SCALE_STEPS[0];
    }
    for (const button of queryAll('[data-scale-action="increase"]')) {
      button.disabled = scale >= TRANSCRIPT_SCALE_STEPS[TRANSCRIPT_SCALE_STEPS.length - 1];
    }
    for (const button of queryAll('[data-scale-action="reset"]')) {
      button.classList?.toggle("active", scale === DEFAULT_TRANSCRIPT_SCALE);
      button.setAttribute?.("aria-pressed", String(scale === DEFAULT_TRANSCRIPT_SCALE));
    }
    const settingsSelect = query('[data-setting="transcript_scale_percent"]');
    if (settingsSelect) settingsSelect.value = String(scale);
  }

  function setScale(nextValue, { persist = true } = {}) {
    const surface = activeReadingSurface();
    const anchor = surface ? captureScrollAnchor(surface.scroller, surface.paragraphs) : null;
    const scale = store.setScale(nextValue, { persist });

    // Обновляем только CSS-переменную и мелкие подписи кнопок без перерисовки текста.
    applyScaleStyleOnly(scale);
    syncScaleControls(scale);

    if (surface && anchor) {
      restoreScrollAnchor(surface.scroller, anchor);
    }
    return scale;
  }

  function increase() {
    return setScale(stepTranscriptScale(store.getScale(), 1));
  }

  function decrease() {
    return setScale(stepTranscriptScale(store.getScale(), -1));
  }

  function reset() {
    return setScale(DEFAULT_TRANSCRIPT_SCALE);
  }

  function applyPanelState() {
    const strings = getReadingStrings(language);
    const shell = query(".app-shell");
    const sidebarToggle = query("#sidebar-toggle");
    if (shell) {
      if (shell.dataset) shell.dataset.sidebarCollapsed = String(sidebarCollapsed);
      shell.setAttribute?.("data-sidebar-collapsed", String(sidebarCollapsed));
    }
    if (sidebarToggle) {
      const label = sidebarCollapsed ? strings.sidebarExpandLabel : strings.sidebarCollapseLabel;
      sidebarToggle.setAttribute?.("aria-expanded", String(!sidebarCollapsed));
      sidebarToggle.setAttribute?.("aria-label", label);
      sidebarToggle.setAttribute?.("title", label);
    }

    const paramsPanel = query("#live-params-panel");
    const paramsToggle = query("#live-params-toggle");
    if (paramsPanel) paramsPanel.hidden = liveParamsCollapsed;
    if (paramsToggle) {
      const label = liveParamsCollapsed ? strings.liveParamsShowLabel : strings.liveParamsHideLabel;
      paramsToggle.setAttribute?.("aria-expanded", String(!liveParamsCollapsed));
      paramsToggle.setAttribute?.("aria-label", label);
      paramsToggle.setAttribute?.("title", label);
      paramsToggle.textContent = strings.liveParamsButton;
    }
  }

  function applyViewportLayout(width) {
    const nextNarrow = Number.isFinite(width)
      ? width <= NARROW_BREAKPOINT_PX
      : Boolean(win?.matchMedia?.(`(max-width: ${NARROW_BREAKPOINT_PX}px)`).matches);

    if (nextNarrow !== narrowViewport) {
      narrowViewport = nextNarrow;
      userSidebarOverride = null;
      userLiveParamsOverride = null;
    }
    sidebarCollapsed = userSidebarOverride !== null ? userSidebarOverride : narrowViewport;
    liveParamsCollapsed = userLiveParamsOverride !== null ? userLiveParamsOverride : narrowViewport;
    applyPanelState();
    return { narrow: narrowViewport, sidebarCollapsed, liveParamsCollapsed };
  }

  function updateResultDetails(result) {
    lastResult = result || null;
    const strings = getReadingStrings(language);
    const title = query("#result-title");
    const summaryPill = query("#result-summary-pill");
    const status = query("#result-status");
    const body = query("#result-details-body");
    const footer = query("#result-meta-footer");

    if (!result || !Array.isArray(result.files) || result.files.length === 0) {
      if (footer) footer.hidden = true;
      if (title) {
        title.textContent = strings.resultTitle;
        title.removeAttribute?.("title");
      }
      if (summaryPill) {
        summaryPill.textContent = "";
        summaryPill.hidden = true;
      }
      if (status) status.textContent = strings.resultEmptyStatus;
      if (body && typeof doc?.createElement === "function") {
        const hint = doc.createElement("p");
        hint.className = "muted";
        hint.textContent = strings.resultDetailsEmptyHint;
        body.replaceChildren?.(hint);
      }
      return;
    }

    const files = result.files;
    const tracks = files[0].tracks;
    const firstName = tracks ? strings.podcastLabel : basenameOf(files[0].input_path) || strings.resultTitle;
    if (title) {
      title.textContent = files.length === 1 ? firstName : `${firstName} (+${files.length - 1})`;
      title.setAttribute?.("title", title.textContent);
    }

    const formats = [...new Set(
      files.flatMap((file) => (file.outputs || []).map((item) => String(item.format || "").toUpperCase()).filter(Boolean)),
    )];
    if (summaryPill) {
      const parts = [strings.resultFilesSummary(files.length)];
      if (formats.length) parts.push(formats.join(" · "));
      summaryPill.textContent = parts.join(" · ");
      summaryPill.hidden = false;
    }
    if (status) status.textContent = tracks ? strings.podcastStatus(tracks.length) : strings.resultProcessedStatus(files.length);

    if (!body || typeof doc?.createElement !== "function") return;
    const nodes = [];
    for (const file of files) {
      const item = doc.createElement("div");
      item.className = "details-file-item";
      const heading = doc.createElement("strong");
      heading.textContent = file.tracks ? strings.podcastLabel : basenameOf(file.input_path) || strings.resultTitle;
      item.append(heading);

      const fileFormats = (file.outputs || []).map((output) => String(output.format || "").toUpperCase()).filter(Boolean);
      if (fileFormats.length) {
        const meta = doc.createElement("span");
        meta.className = "muted";
        meta.textContent = `${strings.resultDetailsFormats}: ${fileFormats.join(", ")}`;
        item.append(meta);
      }
      nodes.push(item);
    }

    const codes = new Set();
    const kinds = new Set();
    for (const file of files) {
      for (const { language } of file.language_segments ?? []) if (language) codes.add(language.toUpperCase());
      for (const { speaker_status } of file.segments ?? []) {
        if (Object.hasOwn(strings.speakers, speaker_status)) kinds.add(speaker_status);
      }
    }
    const languages = [...codes].join(", ");
    if (footer) {
      const languageLegend = query("#result-language-legend");
      languageLegend.hidden = !languages;
      languageLegend.textContent = languages ? `${strings.languages}: ${languages}` : "";
      const speakerLegend = query("#result-speaker-legend");
      speakerLegend.hidden = !kinds.size;
      const labels = Object.keys(strings.speakers).filter((kind) => kinds.has(kind)).map((kind) => strings.speakers[kind]);
      speakerLegend.textContent = kinds.size ? strings.speakerLegend(labels.join("; "), kinds.has("known")) : "";
      footer.hidden = languageLegend.hidden && speakerLegend.hidden;
    }
    if (languages) {
      const langRow = doc.createElement("p");
      langRow.className = "muted";
      langRow.textContent = `${strings.resultDetailsLanguages}: ${languages}`;
      nodes.push(langRow);
    }

    if (kinds.size) {
      const speakerRow = doc.createElement("p");
      speakerRow.className = "muted";
      speakerRow.textContent = `${strings.resultDetailsSpeakers}: ${strings.resultDetailsSpeakersPresent}`;
      nodes.push(speakerRow);
    }

    body.replaceChildren?.(...nodes);
  }

  function setLanguage(nextLanguage) {
    language = String(nextLanguage || "").toLowerCase().startsWith("en") ? "en" : "ru";
    const strings = getReadingStrings(language);
    if (doc?.documentElement) doc.documentElement.lang = language;
    for (const item of queryAll(".nav-item[data-page-target]")) {
      const label = strings.navigation[item.dataset.pageTarget];
      if (label) item.replaceChildren(item.firstElementChild, label);
    }
    for (const [selector, label] of [
      ["#app-sidebar", strings.sidebar], [".sidebar-nav", strings.sections], [".toolbar", strings.toolbar],
      ["#search-focus", strings.openSearch], ["#appearance-button", strings.appearance],
    ]) query(selector)?.setAttribute("aria-label", label);
    query("#global-search")?.setAttribute("placeholder", strings.search);
    const subtitle = query(".brand span");
    const footer = query(".sidebar-footer span");
    if (subtitle) subtitle.textContent = strings.subtitle;
    if (footer) footer.textContent = strings.footer;

    const podcastLabel = query("#asr-podcast-label");
    const podcastHelp = query("#asr-podcast-help");
    if (podcastLabel) podcastLabel.textContent = strings.podcastLabel;
    if (podcastHelp) podcastHelp.textContent = strings.podcastHelp;
    const langPill = query("#language-toggle") || query(".language-pill");
    if (langPill) {
      langPill.textContent = strings.langPill;
      langPill.setAttribute?.("aria-label", strings.langToggleLabel);
      langPill.setAttribute?.("title", strings.langToggleLabel);
    }

    for (const popover of queryAll("[data-scale-popover]")) {
      popover.setAttribute?.("aria-label", strings.scaleDialogLabel);
    }
    for (const heading of queryAll("[data-scale-heading]")) {
      heading.textContent = strings.scaleTitle;
    }
    for (const stepper of queryAll(".scale-stepper")) {
      stepper.setAttribute?.("aria-label", strings.scaleStepperLabel);
    }
    for (const presets of queryAll(".scale-presets")) {
      presets.setAttribute?.("aria-label", strings.scalePresetsLabel);
    }
    for (const button of queryAll('[data-scale-action="decrease"]')) {
      button.setAttribute?.("aria-label", strings.scaleDecreaseLabel);
      button.setAttribute?.("title", strings.scaleDecreaseLabel);
    }
    for (const button of queryAll('[data-scale-action="increase"]')) {
      button.setAttribute?.("aria-label", strings.scaleIncreaseLabel);
      button.setAttribute?.("title", strings.scaleIncreaseLabel);
    }
    for (const button of queryAll('[data-scale-action="reset"]')) {
      button.textContent = strings.scaleResetShort;
      button.setAttribute?.("aria-label", strings.scaleResetLabel);
      button.setAttribute?.("title", strings.scaleResetLabel);
    }

    const detailsBtn = query("#result-details-btn");
    if (detailsBtn) {
      detailsBtn.textContent = strings.resultDetailsButton;
      detailsBtn.setAttribute?.("aria-label", strings.resultDetailsLabel);
      detailsBtn.setAttribute?.("title", strings.resultDetailsLabel);
    }
    const detailsPopover = query("#result-details-popover");
    if (detailsPopover) detailsPopover.setAttribute?.("aria-label", strings.resultDetailsTitle);
    const detailsTitle = query('[data-i18n-result="detailsTitle"]');
    if (detailsTitle) detailsTitle.textContent = strings.resultDetailsTitle;

    const copyResult = query("#copy-result");
    if (copyResult) {
      copyResult.textContent = strings.copyButton;
      copyResult.setAttribute?.("aria-label", strings.copyResultLabel);
      copyResult.setAttribute?.("title", strings.copyResultLabel);
    }
    const resultLlm = query("#result-to-llm");
    if (resultLlm) {
      resultLlm.textContent = strings.llmButton;
      resultLlm.setAttribute?.("aria-label", strings.llmResultLabel);
      resultLlm.setAttribute?.("title", strings.llmResultLabel);
    }

    const liveHeading = query("#live-transcript-heading");
    if (liveHeading) liveHeading.textContent = strings.liveTranscriptHeading;
    const liveText = query("#live-text");
    if (liveText) liveText.setAttribute?.("data-placeholder", strings.livePlaceholder);
    const liveCopy = query("#live-copy");
    if (liveCopy) {
      liveCopy.textContent = strings.copyButton;
      liveCopy.setAttribute?.("aria-label", strings.copyLiveLabel);
      liveCopy.setAttribute?.("title", strings.copyLiveLabel);
    }
    const liveLlm = query("#live-llm");
    if (liveLlm) {
      liveLlm.textContent = strings.llmButton;
      liveLlm.setAttribute?.("aria-label", strings.llmLiveLabel);
      liveLlm.setAttribute?.("title", strings.llmLiveLabel);
    }
    const liveRecBtn = query("#live-recording-btn");
    if (liveRecBtn) {
      liveRecBtn.textContent = strings.liveRecordingButton;
      liveRecBtn.setAttribute?.("aria-label", strings.liveRecordingLabel);
      liveRecBtn.setAttribute?.("title", strings.liveRecordingLabel);
    }
    const liveRecPopover = query("#live-recording-popover");
    if (liveRecPopover) liveRecPopover.setAttribute?.("aria-label", strings.liveRecordingTitle);
    const liveRecTitle = query('[data-i18n-live="recordingTitle"]');
    if (liveRecTitle) liveRecTitle.textContent = strings.liveRecordingTitle;
    const liveRecHint = query('[data-i18n-live="recordingHint"]');
    if (liveRecHint) liveRecHint.textContent = strings.liveRecordingHint;

    const settingsScaleLabel = query("#settings-scale-label");
    if (settingsScaleLabel) settingsScaleLabel.textContent = strings.settingsScaleLabel;

    syncScaleControls(store.getScale());
    applyPanelState();
    updateResultDetails(lastResult);
    return language;
  }

  for (const pair of popoverPairs) {
    listen(pair.trigger, "click", (event) => {
      event?.stopPropagation?.();
      togglePopover(pair);
    });
  }

  for (const option of queryAll("[data-scale-value]")) {
    listen(option, "click", () => {
      const value = Number(option.dataset?.scaleValue ?? option.getAttribute?.("data-scale-value"));
      setScale(value);
    });
  }
  for (const button of queryAll('[data-scale-action="decrease"]')) {
    listen(button, "click", () => decrease());
  }
  for (const button of queryAll('[data-scale-action="increase"]')) {
    listen(button, "click", () => increase());
  }
  for (const button of queryAll('[data-scale-action="reset"]')) {
    listen(button, "click", () => reset());
  }

  const sidebarToggle = query("#sidebar-toggle");
  if (sidebarToggle) {
    listen(sidebarToggle, "click", () => {
      sidebarCollapsed = !sidebarCollapsed;
      userSidebarOverride = sidebarCollapsed;
      applyPanelState();
    });
  }

  const liveParamsToggle = query("#live-params-toggle");
  if (liveParamsToggle) {
    listen(liveParamsToggle, "click", () => {
      liveParamsCollapsed = !liveParamsCollapsed;
      userLiveParamsOverride = liveParamsCollapsed;
      applyPanelState();
    });
  }

  const langToggle = query("#language-toggle");
  if (langToggle) {
    listen(langToggle, "click", () => {
      const next = language === "ru" ? "en" : "ru";
      setLanguage(next);
      if (onLanguageChange) onLanguageChange(next);
    });
  }

  listen(doc, "click", (event) => {
    const target = event?.target;
    if (!target) return;
    const insideAny = popoverPairs.some(
      (pair) => pair.trigger === target || pair.popover === target
        || pair.trigger.contains?.(target) || pair.popover.contains?.(target),
    );
    if (!insideAny) closePopovers();
  });

  listen(doc, "keydown", (event) => {
    if (event.key === "Escape") {
      const openPair = popoverPairs.find((pair) => !pair.popover.hidden);
      if (openPair) {
        event.preventDefault?.();
        closePopovers(null, openPair.popover);
      }
      return;
    }

    const action = matchScaleShortcut(event);
    if (!action) return;
    if (!activeReadingSurface()) return;
    event.preventDefault?.();
    if (action === "increase") increase();
    else if (action === "decrease") decrease();
    else reset();
  });

  if (typeof win?.matchMedia === "function") {
    const media = win.matchMedia(`(max-width: ${NARROW_BREAKPOINT_PX}px)`);
    const onMediaChange = () => applyViewportLayout(media.matches ? NARROW_BREAKPOINT_PX : NARROW_BREAKPOINT_PX + 1);
    if (typeof media.addEventListener === "function") {
      media.addEventListener("change", onMediaChange);
      cleanups.push(() => media.removeEventListener?.("change", onMediaChange));
    }
    applyViewportLayout(Number.isFinite(win.innerWidth) ? win.innerWidth : (media.matches ? NARROW_BREAKPOINT_PX : 1280));
  } else {
    applyViewportLayout(Number.isFinite(win?.innerWidth) ? win.innerWidth : 1280);
  }

  applyScaleStyleOnly(store.getScale());
  setLanguage(language);

  return {
    getScale: () => store.getScale(),
    getLanguage: () => language,
    setScale,
    increase,
    decrease,
    reset,
    setLanguage,
    closePopovers: () => closePopovers(),
    updateResultDetails,
    applyViewportLayout,
    isSidebarCollapsed: () => sidebarCollapsed,
    isLiveParamsCollapsed: () => liveParamsCollapsed,
    destroy() {
      while (cleanups.length) cleanups.pop()();
    },
  };
}
