// Interactive transcript view and audio playback for the Result and Live pages.
// The transcript text is always rendered through text nodes so `textContent`
// stays byte-identical to the original export; word spans only wrap existing
// characters and carry timing metadata for highlighting and click-to-play.

import { setupTranscriptFind } from "./transcript-find.js";
import { editedTimings, setupResultMedia } from "./result-media.js";

export const TRANSCRIPT_PAGE_LIMIT = 500;
export const SEEK_KEY_STEP_MS = 1000;

const SURFACE_STRINGS = Object.freeze({
  ru: Object.freeze({
    play: "Воспроизвести",
    pause: "Пауза",
    stop: "Остановить воспроизведение",
    stopping: "Остановить",
    follow: "К воспроизведению",
    rebind: "Выбрать исходник",
    fragments: "По фрагментам",
    noAudio: "Звук не сохранялся",
    missing: "Исходник не найден или изменён. Выберите исходный файл.",
    file: "Файл",
    resultFile: "Файл результата",
    keepSource: "Оставить исходник до закрытия результата",
    noDevice: "Звук недоступен: не найдено устройство воспроизведения.",
    sourceUnavailable: (error) => `Исходник недоступен: ${error}`,
    playbackError: (error) => `Ошибка воспроизведения: ${error}`,
    playing: "Воспроизведение",
    paused: "Пауза",
    stopped: "Остановлено",
    rebindDone: "Исходник обновлён.",
    rebindDialog: "Выберите исходный аудио- или видеофайл.",
    wordLabel: (word) => `Прослушать слово «${word}»`,
    fragmentLabel: "Прослушать фрагмент",
    seekLabel: "Позиция воспроизведения",
    playLabel: "Воспроизведение",
    edit: "Редактировать",
    done: "Готово",
    editLabel: "Редактировать текст результата",
    doneLabel: "Завершить редактирование",
    editorLabel: "Текст результата",
    playCaret: "▶ С места курсора",
    pauseCaret: "❚❚ Пауза",
    playCaretLabel: "Воспроизвести с места курсора (Ctrl+Enter)",
    pauseCaretLabel: "Пауза (Ctrl+Enter)",
    editHint: "Установите курсор и нажмите Ctrl+Enter, чтобы прослушать это место.",
    exportTxt: "Экспорт TXT",
    exportTxtLabel: "Сохранить отредактированный текст в новый TXT-файл",
    exported: (name) => `Сохранено: ${name}`,
    exportFailed: (error) => `Не удалось сохранить TXT: ${error}`,
  }),
  en: Object.freeze({
    play: "Play",
    pause: "Pause",
    stop: "Stop playback",
    stopping: "Stop",
    follow: "Back to playback",
    rebind: "Choose source",
    fragments: "By fragments",
    noAudio: "Audio was not saved",
    missing: "The source was moved or changed. Choose the original file.",
    file: "File",
    resultFile: "Result file",
    keepSource: "Keep the source until the result is closed",
    noDevice: "Sound unavailable: no playback device was found.",
    sourceUnavailable: (error) => `Source unavailable: ${error}`,
    playbackError: (error) => `Playback error: ${error}`,
    playing: "Playing",
    paused: "Paused",
    stopped: "Stopped",
    rebindDone: "Source updated.",
    rebindDialog: "Choose the original audio or video file.",
    wordLabel: (word) => `Play word “${word}”`,
    fragmentLabel: "Play fragment",
    seekLabel: "Playback position",
    playLabel: "Playback",
    edit: "Edit",
    done: "Done",
    editLabel: "Edit transcript text",
    doneLabel: "Finish editing",
    editorLabel: "Transcript text",
    playCaret: "▶ From caret",
    pauseCaret: "❚❚ Pause",
    playCaretLabel: "Play from caret (Ctrl+Enter)",
    pauseCaretLabel: "Pause (Ctrl+Enter)",
    editHint: "Place the caret and press Ctrl+Enter to listen to this spot.",
    exportTxt: "Export TXT",
    exportTxtLabel: "Save edited text as a new TXT file",
    exported: (name) => `Saved: ${name}`,
    exportFailed: (error) => `Could not save TXT: ${error}`,
  }),
});

export function isNoDeviceError(message) {
  return /не найдено устройство (вывода|воспроизведения)|no (default )?(audio )?(output|playback) device|output device not found/i.test(String(message ?? ""));
}

export function playbackErrorText(message, english = false) {
  const strings = english ? SURFACE_STRINGS.en : SURFACE_STRINGS.ru;
  const raw = String(message ?? "").trim();
  if (isNoDeviceError(raw)) return strings.noDevice;
  if (raw === "source_unavailable" || /Исходник недоступен|не совпадает с исходником/.test(raw)) return strings.missing;
  if (/(исход|не найден|недоступ|missing|not found|source|file)/i.test(raw)) return strings.sourceUnavailable(raw);
  return strings.playbackError(raw || "—");
}

function stringsFor(doc) {
  const lang = String(doc?.documentElement?.lang || "ru").toLowerCase();
  return lang.startsWith("en") ? SURFACE_STRINGS.en : SURFACE_STRINGS.ru;
}

/**
 * Normalizes a word from `get_transcript_page`. Offsets are UTF-16 ranges into
 * the segment text, end excluded, `origin` is `asr` or `aligned`.
 */
export function normalizeWord(raw, textLength) {
  if (!raw || typeof raw !== "object") return null;
  const from = Number.isInteger(raw.from_utf16) ? raw.from_utf16 : null;
  const to = Number.isInteger(raw.to_utf16) ? raw.to_utf16 : null;
  if (from === null || to === null || from < 0 || to <= from || to > textLength) return null;
  if (!Number.isFinite(raw.start_ms) || !Number.isFinite(raw.end_ms)) return null;
  const start = Math.max(0, Math.trunc(raw.start_ms));
  const end = Math.max(0, Math.trunc(raw.end_ms));
  if (raw.start_ms < 0 || end <= start) return null;
  const origin = raw.origin === "aligned" ? "aligned" : "asr";
  return { from_utf16: from, to_utf16: to, start_ms: start, end_ms: end, origin };
}

export function normalizeSegment(raw) {
  if (!raw || typeof raw !== "object") return null;
  const id = Number.isSafeInteger(raw.id) && raw.id >= 0 ? raw.id : null;
  if (id === null) return null;
  const text = typeof raw.text === "string" ? raw.text : "";
  const words = Array.isArray(raw.words)
    ? raw.words.map((word) => normalizeWord(word, text.length)).filter(Boolean)
    : [];
  const start = Number.isFinite(raw.start_ms) ? Math.max(0, Math.trunc(raw.start_ms)) : 0;
  const end = Number.isFinite(raw.end_ms) ? Math.max(start, Math.trunc(raw.end_ms)) : start;
  const segment = { id, text, start_ms: start, end_ms: end, words };
  if (typeof raw.speaker === "string" && raw.speaker) segment.speaker = raw.speaker;
  if (typeof raw.language === "string" && raw.language) segment.language = raw.language;
  return segment;
}

export function normalizeTranscriptPage(payload) {
  const segments = Array.isArray(payload?.segments)
    ? payload.segments.map(normalizeSegment).filter(Boolean)
    : [];
  const total = Number.isSafeInteger(payload?.total) && payload.total >= 0 ? payload.total : segments.length;
  const durationMs = Number.isFinite(payload?.duration_ms) && payload.duration_ms > 0
    ? Math.trunc(payload.duration_ms)
    : 0;
  const available = payload?.available === true;
  return { segments, total, duration_ms: durationMs, available };
}

/** First word covering `positionMs` (start inclusive, end exclusive). */
export function activeWordAt(words, positionMs) {
  if (!Array.isArray(words) || !Number.isFinite(positionMs)) return null;
  let found = -1;
  let low = 0;
  let high = words.length - 1;
  while (low <= high) {
    const mid = (low + high) >> 1;
    if (words[mid].start_ms <= positionMs) {
      found = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }
  if (found < 0) return null;
  // Prefer the latest-starting word that still covers the position; known
  // pauses (end <= position) never carry the highlight to the next word.
  for (let index = found; index >= 0 && index >= found - 64; index -= 1) {
    const word = words[index];
    if (positionMs < word.end_ms && word.end_ms > word.start_ms) return index;
    if (word.start_ms < positionMs && word.end_ms <= positionMs && index < found) {
      // Earlier starts are even less likely to cover the position.
      if (words[found].start_ms !== word.start_ms && found - index > 8) break;
    }
  }
  return null;
}

/**
 * Maps segment words onto absolute UTF-16 ranges of the original transcript
 * text. Segments are matched in order so repeated occurrences resolve to their
 * own place; segments whose text was changed by exports are left plain.
 */
export function mapSegmentWords(text, segments, fileId = null, withGaps = false) {
  const source = typeof text === "string" ? text : "";
  const ranges = [];
  let cursor = 0;
  let lastTo = 0;
  for (const segment of Array.isArray(segments) ? segments : []) {
    const segmentText = typeof segment?.text === "string" ? segment.text : "";
    if (!segmentText) continue;
    const start = source.indexOf(segmentText, cursor);
    if (start < 0) continue;
    cursor = start + segmentText.length;
    let previousTo = 0;
    const before = ranges.length;
    const words = Array.isArray(segment.words) ? segment.words : [];
    function addFragment(from, to, partial) {
      if (!(segment.end_ms > segment.start_ms) || from >= to) return;
      if (partial && (!withGaps || !/[\p{L}\p{N}]/u.test(source.slice(from, to)))) return;
      ranges.push({
        from, to, fileId, segmentId: segment.id, wordIndex: before - ranges.length - 1,
        startMs: segment.start_ms, endMs: segment.end_ms, origin: "fragment", partial,
      });
    }
    for (let wordIndex = 0; wordIndex < words.length; wordIndex += 1) {
      const word = words[wordIndex];
      if (!word || word.from_utf16 < previousTo || word.from_utf16 >= word.to_utf16) continue;
      const from = start + word.from_utf16;
      const to = start + word.to_utf16;
      if (from < lastTo || to > cursor) continue;
      addFragment(start + previousTo, from, true);
      ranges.push({
        from, to, fileId, segmentId: segment.id, wordIndex,
        startMs: word.start_ms, endMs: word.end_ms, origin: word.origin,
      });
      previousTo = word.to_utf16;
      lastTo = to;
    }
    // Unaligned words can be clicked/selected, but have no individual
    // timestamp: use the whole utterance and never guess a highlight.
    addFragment(start + previousTo, cursor, ranges.length > before);
  }
  return ranges;
}

/**
 * Fallback for a finalized Live transcript when `get_transcript_page` has no
 * words: adapts WordInfo entries (`word`, `start`, `end` in seconds).
 */
export function segmentsFromLiveWords(text, words, durationMs = 0) {
  const source = typeof text === "string" ? text : "";
  if (!source) return [];
  const mapped = [];
  let cursor = 0;
  for (const raw of Array.isArray(words) ? words : []) {
    if (!raw || typeof raw !== "object") continue;
    const word = typeof raw.word === "string" ? raw.word : typeof raw.text === "string" ? raw.text : "";
    if (!word) continue;
    const at = source.indexOf(word, cursor);
    if (at < 0) continue;
    if (!Number.isFinite(raw.start) || !Number.isFinite(raw.end)) continue;
    const startMs = Math.max(0, Math.round(raw.start * 1000));
    const endMs = Math.max(0, Math.round(raw.end * 1000));
    if (endMs < startMs) continue;
    mapped.push({
      from_utf16: at, to_utf16: at + word.length,
      start_ms: startMs, end_ms: endMs, origin: "asr",
    });
    cursor = at + word.length;
  }
  const longest = mapped.reduce((max, word) => Math.max(max, word.end_ms), 0);
  const end = Number.isFinite(durationMs) && durationMs > 0 ? Math.trunc(durationMs) : longest;
  return [{ id: 0, text: source, start_ms: 0, end_ms: end, words: mapped }];
}

function segmentStart(segment) {
  return Number.isFinite(segment?.start_ms) ? Math.max(0, Math.trunc(segment.start_ms)) : 0;
}

// Track UTF-16 changes, not matches of edited text: two identical phrases can
// have different timestamps. The post-input caret disambiguates repeated text.
function recordEdit(file, value, caret) {
  const previous = file.draft ?? file.transcript;
  if (previous === value) return;
  if (value === file.transcript) {
    file.edits.length = 0;
    return;
  }
  let from = 0;
  const limit = Math.min(previous.length, value.length);
  let tail = 0;
  while (tail < limit && value.length - tail > caret &&
         previous[previous.length - tail - 1] === value[value.length - tail - 1]) tail++;
  while (from < limit - tail && previous[from] === value[from]) from++;
  const to = value.length - tail;
  const oldEnd = previous.length - tail;
  const last = file.edits.at(-1);
  if (last && last.from === from && last.to === oldEnd && last.removed === value.slice(from, to)) {
    file.edits.pop();
    return;
  }
  file.edits.push({ from, to, delta: value.length - previous.length, removed: previous.slice(from, oldEnd) });
}

export function caretTimeMs(source, segments, offset, edits = []) {
  if (!segments.length) return null;
  let caret = Math.max(0, offset);
  let inserted = false;
  for (let i = edits.length - 1; i >= 0; i--) {
    const { from, to, delta } = edits[i];
    if (caret < from) continue;
    if (caret < to) {
      inserted = true;
      caret = from;
    } else {
      caret -= delta;
    }
  }
  let cursor = 0;
  let previous = null;
  for (const segment of segments) {
    if (!segment.text) continue;
    const start = source.indexOf(segment.text, cursor);
    if (start < 0) continue;
    cursor = start + segment.text.length;
    if (caret < start) return segmentStart(previous ?? segment);
    previous = segment;
    if (caret >= cursor) continue;
    if (!inserted) {
      const local = caret - start;
      const word = segment.words?.find(w => local >= w.from_utf16 && local < w.to_utf16);
      if (word) return word.start_ms;
    }
    return segmentStart(segment);
  }
  return previous ? segmentStart(previous) : null;
}

function fileStem(inputPath) {
  const base = String(inputPath || "").split(/[\\/]/).pop() || "";
  const withoutExt = base.replace(/\.[^.]+$/, "");
  const safe = withoutExt.replace(/[\\/:*?"<>|]+/g, "_").trim();
  return safe || "transcript";
}

/** A fresh TXT name that never collides with the original outputs. */
export function exportTxtName(inputPath, existingPaths = []) {
  const stem = fileStem(inputPath);
  const taken = new Set();
  for (const item of Array.isArray(existingPaths) ? existingPaths : []) {
    const name = String(item || "").split(/[\\/]/).pop();
    if (name) taken.add(name.toLowerCase());
  }
  let name = `${stem}-edited.txt`;
  let copy = 2;
  while (taken.has(name.toLowerCase())) {
    name = `${stem}-edited-${copy}.txt`;
    copy += 1;
  }
  return name;
}

function sortedByStart(ranges) {
  return ranges.filter(range => !range.partial).sort((left, right) => left.startMs - right.startMs || left.endMs - right.endMs);
}

/** Range covering `positionMs` in a time-sorted range list. */
export function activeRangeAt(sortedRanges, positionMs) {
  if (!Array.isArray(sortedRanges) || !sortedRanges.length || !Number.isFinite(positionMs)) return null;
  let found = -1;
  let low = 0;
  let high = sortedRanges.length - 1;
  while (low <= high) {
    const mid = (low + high) >> 1;
    if (sortedRanges[mid].startMs <= positionMs) {
      found = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }
  for (let index = found; index >= 0; index -= 1) {
    const range = sortedRanges[index];
    if (positionMs < range.endMs && range.endMs > range.startMs) return range;
    if (found - index > 512) break;
  }
  return null;
}

export function formatPlaybackTime(milliseconds) {
  const total = Math.max(0, Math.floor((Number.isFinite(milliseconds) ? milliseconds : 0) / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor(total / 60) % 60;
  const seconds = String(total % 60).padStart(2, "0");
  return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${seconds}` : `${minutes}:${seconds}`;
}

function textNode(doc, value) {
  return typeof doc?.createTextNode === "function" ? doc.createTextNode(value) : value;
}

function makeWordSpan(doc, range, wordText, strings) {
  const span = doc.createElement("span");
  const fragment = range.origin === "fragment";
  span.className = fragment ? "transcript-fragment" : "transcript-word";
  const set = (name, value) => {
    span.setAttribute?.(name, value);
    if (name.startsWith("data-")) {
      const key = name.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
      span.dataset[key] = String(value);
    }
  };
  set("data-file-id", range.fileId ?? "");
  set("data-segment-id", String(range.segmentId));
  set("data-word-index", String(range.wordIndex));
  set("data-start-ms", String(range.startMs));
  set("data-end-ms", String(range.endMs));
  set("data-origin", range.origin || "asr");
  span.setAttribute?.("role", "button");
  span.setAttribute?.("tabindex", "-1");
  span.setAttribute?.("aria-label", fragment ? `${strings.fragmentLabel}: ${wordText}` : strings.wordLabel(wordText));
  span.setAttribute?.("data-active", "false");
  if ("tabIndex" in span) span.tabIndex = -1;
  span.textContent = wordText;
  return span;
}

/**
 * Renders `text` exactly (same characters, same newlines) with word spans for
 * `ranges`. Paragraph nodes match reading.js (`.transcript-paragraph`).
 */
export function renderTranscriptWords(container, text, ranges, options = {}, doc = container?.ownerDocument || globalThis.document) {
  if (!container) return;
  const source = typeof text === "string" ? text : "";
  const strings = options.strings || stringsFor(doc);
  if (!source) {
    if (typeof container.replaceChildren === "function") container.replaceChildren();
    else container.textContent = "";
    return;
  }
  const clean = Array.isArray(ranges)
    ? ranges.filter((range) => range && range.from >= 0 && range.to <= source.length && range.to > range.from)
      .sort((left, right) => left.from - right.from)
    : [];
  const nodes = [];
  let rangeIndex = 0;
  let paragraphIndex = 0;
  let position = 0;
  const pattern = /\r?\n+/g;
  const chunks = [];
  let match = pattern.exec(source);
  while (match) {
    if (match.index > position) chunks.push([source.slice(position, match.index), position, false]);
    chunks.push([match[0], match.index, true]);
    position = match.index + match[0].length;
    match = pattern.exec(source);
  }
  if (position < source.length) chunks.push([source.slice(position), position, false]);

  for (const [part, start, isNewline] of chunks) {
    if (isNewline) {
      nodes.push(textNode(doc, part));
      continue;
    }
    const end = start + part.length;
    const paragraph = doc.createElement("span");
    paragraph.className = "transcript-paragraph";
    paragraph.setAttribute?.("data-paragraph-index", String(paragraphIndex));
    if (paragraph.dataset) {
      paragraph.dataset.paragraphIndex = String(paragraphIndex);
      paragraph.dataset.textOffset = String(start);
    }
    paragraphIndex += 1;
    let cursor = start;
    while (rangeIndex < clean.length && clean[rangeIndex].to <= start) rangeIndex += 1;
    let index = rangeIndex;
    while (index < clean.length && clean[index].from < end) {
      const range = clean[index];
      const from = Math.max(range.from, start);
      const to = Math.min(range.to, end);
      index += 1;
      if (to <= from) continue;
      if (from > cursor) paragraph.append(textNode(doc, source.slice(cursor, from)));
      paragraph.append(makeWordSpan(doc, range, source.slice(from, to), strings));
      cursor = to;
    }
    if (cursor < end) paragraph.append(textNode(doc, source.slice(cursor, end)));
    nodes.push(paragraph);
  }
  if (typeof container.replaceChildren === "function") container.replaceChildren(...nodes);
  else container.textContent = source;
}

function closestByClass(node, className) {
  let cursor = node;
  while (cursor && cursor.nodeType === 1) {
    if (cursor.classList?.contains(className)) return cursor;
    cursor = cursor.parentElement;
  }
  return null;
}

function attributeOf(element, name) {
  return element?.getAttribute?.(name) ?? element?.dataset?.[name.replace(/^data-/, "").replace(/-([a-z])/g, (_, ch) => ch.toUpperCase())] ?? null;
}

function wordKeyOf(element) {
  return `${attributeOf(element, "data-segment-id")}:${attributeOf(element, "data-word-index")}`;
}

function rangeKey(range) {
  return `${range.segmentId}:${range.wordIndex}`;
}

function barStateOf(state) {
  if (state === "playing") return "playing";
  if (state === "paused") return "paused";
  if (state === "error") return "error";
  return "stopped";
}

function resultDom(doc) {
  return {
    content: doc.querySelector("#result-content"),
    scroller: doc.querySelector("#result-content"),
    bar: doc.querySelector("#playback-bar"),
    fileSelect: doc.querySelector("#result-file-select"),
    filesWrap: doc.querySelector("#result-files"),
    editToggle: doc.querySelector("#result-edit-toggle"),
    exportTxt: doc.querySelector("#result-export-txt"),
    note: null,
  };
}

function liveDom(doc) {
  return {
    content: doc.querySelector("#live-text"),
    scroller: doc.querySelector("#live-transcript-scroll"),
    bar: doc.querySelector("#live-playback-bar"),
    note: doc.querySelector("#live-playback-note"),
    editToggle: null,
    exportTxt: null,
    fileSelect: null,
    filesWrap: null,
  };
}

function barControl(bar, name) {
  if (!bar) return null;
  if (typeof bar.querySelector === "function") {
    const found = bar.querySelector(`[data-playback-action="${name}"]`);
    if (found) return found;
    return null;
  }
  return null;
}

function barSeek(bar, doc) {
  return bar?.querySelector?.("[data-playback-seek]") ?? (doc ? doc.querySelector("#playback-seek") : null);
}

function barSpan(bar, name, doc, resultId) {
  if (resultId && doc) {
    const byId = doc.querySelector(resultId);
    if (byId) return byId;
  }
  return bar?.querySelector?.(`[data-playback-${name}]`) ?? null;
}

export function setupTranscript({
  document: doc = globalThis.document,
  window: win = globalThis.window,
  invoke = null,
  listen = null,
  showToast = null,
} = {}) {
  const cleanups = [];
  let destroyed = false;
  let unlistenPosition = null;

  function strings() { return stringsFor(doc); }
  function call(command, args) {
    if (typeof invoke !== "function") return Promise.reject(new Error("Настольное приложение недоступно."));
    try {
      return Promise.resolve(invoke(command, args));
    } catch (error) {
      return Promise.reject(error);
    }
  }
  function reportError(error) {
    if (showToast) { try { showToast(String(error?.message ?? error)); } catch { /* ignore */ } }
  }

  function createSurface(kind, dom) {
    const surface = {
      kind, dom,
      fileId: null, transcript: "", ranges: [], byStart: [],
      state: "stopped", positionMs: 0, untilMs: null, error: "", following: true,
      durationMs: 0, expectedScroll: null, loadToken: 0, activeKey: null, requestId: 0,
      words: [], wordByKey: new Map(), tabStop: null,
      modeText: "", files: [], current: 0, positions: new Map(),
      editing: false, editor: null, segments: [], audioAvailable: false,
      bar: dom.bar,
      toggle: barControl(dom.bar, "toggle"),
      stop: barControl(dom.bar, "stop"),
      follow: barControl(dom.bar, "follow"),
      rebind: barControl(dom.bar, "rebind"),
      seek: barSeek(dom.bar, doc),
      position: barSpan(dom.bar, "position", doc, kind === "result" ? "#playback-position" : null),
      status: barSpan(dom.bar, "status", doc, kind === "result" ? "#playback-status" : null),
      mode: barSpan(dom.bar, "mode", doc, kind === "result" ? "#playback-mode" : null),
    };
    return surface;
  }

  const resultSurface = createSurface("result", resultDom(doc));
  const liveSurface = createSurface("live", liveDom(doc));
  const surfaces = [resultSurface, liveSurface];
  let resultVisible = !doc.querySelector('[data-page="result"]')?.hidden;
  const media = setupResultMedia({
    doc, win, surface: resultSurface, call, showToast, currentFile: currentResultFile,
    playRange, toggle: togglePlayback,
    publish: (position_ms, state) => handlePosition({ file_id: resultSurface.fileId, position_ms, state }, true),
    reportSource: (error) => markError(resultSurface, error),
  });
  let findScrollTop = null;
  const find = setupTranscriptFind(doc, win, (range) => {
    scrollWordIntoView(resultSurface, range);
    // WebViews can deliver the scroll event after the playback timer expires.
    findScrollTop = resultSurface.dom.scroller.scrollTop;
  });
  if (find) cleanups.push(find.destroy);

  function surfaceState(surface) {
    return {
      fileId: surface.fileId, state: barStateOf(surface.state), rawState: surface.state,
      positionMs: surface.positionMs, durationMs: surface.durationMs, error: surface.error,
      following: surface.following, available: surface.ranges.length > 0 && !surface.modeText, modeText: surface.modeText,
      ranges: surface.ranges.length, files: surface.files.length, current: surface.current,
      editing: Boolean(surface.editing),
    };
  }

  function moveTabStop(surface, element) {
    if (surface.tabStop === element) return;
    surface.tabStop?.setAttribute("tabindex", "-1");
    element?.setAttribute("tabindex", "0");
    surface.tabStop = element;
  }

  function indexWords(surface) {
    const selector = "[data-start-ms]";
    surface.words = Array.from(surface.dom.content?.querySelectorAll?.(selector) ?? []);
    surface.wordByKey.clear();
    for (const word of surface.words) surface.wordByKey.set(wordKeyOf(word), word);
    surface.activeKey = null;
    moveTabStop(surface, surface.words[0] ?? null);
  }

  function activeWordElement(surface) {
    return surface.wordByKey.get(surface.activeKey) ?? null;
  }

  function scrollWordIntoView(surface, element) {
    if (!element) return;
    const scroller = surface.dom.scroller;
    if (!scroller) return;
    if (typeof element.getBoundingClientRect === "function" && typeof scroller.getBoundingClientRect === "function") {
      try {
        const wordRect = element.getBoundingClientRect();
        const viewRect = scroller.getBoundingClientRect();
        const margin = 24;
        if (wordRect.top < viewRect.top + margin || wordRect.bottom > viewRect.bottom - margin) {
          scroller.scrollTop = Math.max(0, scroller.scrollTop + (wordRect.top - viewRect.top) - (scroller.clientHeight || 0) / 3);
          surface.expectedScroll = scroller.scrollTop;
        }
        return;
      } catch { /* fall through */ }
    }
    if (typeof element.scrollIntoView === "function") element.scrollIntoView({ block: "center" });
  }

  function highlight(surface, positionMs) {
    const range = activeRangeAt(surface.byStart, positionMs);
    const key = range ? rangeKey(range) : null;
    if (key === surface.activeKey) return;
    const previous = activeWordElement(surface);
    if (previous) {
      previous.classList.remove("active");
      previous.setAttribute("data-active", "false");
      previous.removeAttribute("aria-current");
    }
    surface.activeKey = key;
    const activeElement = activeWordElement(surface);
    if (!activeElement) return;
    activeElement.classList.add("active");
    activeElement.setAttribute("data-active", "true");
    activeElement.setAttribute("aria-current", "true");
    moveTabStop(surface, activeElement);
    followActiveWord(surface, activeElement);
  }

  function followActiveWord(surface, word) {
    if (!surface.following || (surface.state !== "playing" && surface.state !== "paused")) return;
    if (surface === resultSurface && (doc.fullscreenElement || find?.hasMatches())) return;
    scrollWordIntoView(surface, word);
  }

  function updateBar(surface) {
    const { bar } = surface;
    if (!bar) return;
    const visible = Boolean(surface.fileId);
    bar.hidden = !visible;
    const barState = surface.starting && surface.state === "playing" ? "starting" : barStateOf(surface.state);
    bar.setAttribute?.("data-state", barState);
    if (bar.dataset) bar.dataset.state = barState;
    const labels = strings();
    if (surface.toggle) {
      const playing = surface.state === "playing";
      surface.toggle.textContent = playing ? "❚❚" : "▶";
      const label = playing ? labels.pause : labels.play;
      surface.toggle.setAttribute?.("aria-label", label);
      surface.toggle.setAttribute?.("title", label);
    }
    if (surface.stop) {
      surface.stop.setAttribute?.("aria-label", labels.stop);
      surface.stop.setAttribute?.("title", labels.stop);
    }
    updatePosition(surface);
    if (surface.seek) surface.seek.setAttribute?.("aria-label", labels.seekLabel);
    if (surface.status) {
      const english = labels === SURFACE_STRINGS.en;
      let text = "";
      if (surface.error) text = playbackErrorText(surface.error, english);
      else if (surface.state === "playing") text = labels.playing;
      else if (surface.state === "paused") text = labels.paused;
      else if (surface.state === "stopped" && surface.fileId) text = "";
      surface.status.textContent = text;
    }
    if (surface.mode) surface.mode.textContent = surface.modeText;
    if (surface.follow) surface.follow.hidden = !visible || surface.following;
    if (surface.rebind) {
      surface.rebind.hidden = !visible || !surface.error || isNoDeviceError(surface.error);
      const label = labels.rebind;
      surface.rebind.setAttribute?.("aria-label", label);
      surface.rebind.textContent = label;
    }
    if (surface.follow) surface.follow.textContent = labels.follow;
    if (surface.kind === "result") updateCaretButton(surface);
  }

  function updatePosition(surface) {
    const max = Math.max(0, surface.durationMs);
    if (surface.seek) {
      if (String(surface.seek.max) !== String(max)) surface.seek.max = String(max);
      const value = Math.max(0, Math.min(max || Infinity, Math.round(surface.positionMs)));
      if (Number(surface.seek.value) !== value) surface.seek.value = String(value);
    }
    if (surface.position) {
      const duration = max ? ` / ${formatPlaybackTime(max)}` : "";
      const text = `${formatPlaybackTime(surface.positionMs)}${duration}`;
      if (surface.position.textContent !== text) surface.position.textContent = text;
    }
  }

  function currentResultFile() {
    return resultSurface.files[resultSurface.current] ?? null;
  }

  function draftTextOf(file) {
    if (!file) return "";
    return typeof file.draft === "string" ? file.draft : file.transcript;
  }

  function persistEditor(surface) {
    const file = currentResultFile();
    const editor = surface.editor;
    if (!file || !editor || !surface.editing) return;
    const value = typeof editor.value === "string" ? editor.value : "";
    const length = value.length;
    const start = Number.isFinite(editor.selectionStart) ? Math.max(0, Math.min(length, editor.selectionStart)) : length;
    recordEdit(file, value, start);
    file.draft = value === file.transcript ? null : value;
    const end = Number.isFinite(editor.selectionEnd) ? Math.max(start, Math.min(length, editor.selectionEnd)) : start;
    file.selection = { start, end };
  }

  function updateCaretButton(surface) {
    const button = surface.playCaretButton;
    if (!button) return;
    const labels = strings();
    const playing = surface.state === "playing";
    button.textContent = playing ? labels.pauseCaret : labels.playCaret;
    const label = playing ? labels.pauseCaretLabel : labels.playCaretLabel;
    button.setAttribute?.("aria-label", label);
    button.setAttribute?.("title", label);
  }

  function syncEditControls() {
    const surface = resultSurface;
    const labels = strings();
    const file = currentResultFile();
    const hasFiles = Boolean(file);
    const toggle = surface.dom.editToggle;
    if (toggle) {
      toggle.disabled = !hasFiles;
      toggle.setAttribute?.("aria-pressed", String(surface.editing));
      toggle.textContent = surface.editing ? labels.done : labels.edit;
      const label = surface.editing ? labels.doneLabel : labels.editLabel;
      toggle.setAttribute?.("aria-label", label);
      toggle.setAttribute?.("title", label);
    }
    const exportButton = surface.dom.exportTxt;
    if (exportButton) {
      exportButton.disabled = !hasFiles || !draftTextOf(file);
      exportButton.textContent = labels.exportTxt;
      exportButton.setAttribute?.("aria-label", labels.exportTxtLabel);
      exportButton.setAttribute?.("title", labels.exportTxtLabel);
    }
    const editor = surface.editor;
    if (editor) {
      editor.setAttribute?.("aria-label", labels.editorLabel);
      const hint = surface.dom.content?.querySelector?.(".result-editor-hint");
      if (hint) hint.textContent = labels.editHint;
    }
    updateCaretButton(surface);
  }

  function outputList() {
    const list = doc.createElement("ul");
    list.className = "result-output-list";
    for (const item of currentResultFile()?.outputs ?? []) {
      const row = doc.createElement("li");
      row.textContent = typeof item?.path === "string" ? item.path : "";
      list.append(row);
    }
    return list;
  }

  function renderEditor(surface) {
    const content = surface.dom.content;
    const labels = strings();
    const file = currentResultFile();
    const wrapper = doc.createElement("div");
    wrapper.className = "result-editor-wrap";
    const toolbar = doc.createElement("div");
    toolbar.className = "result-editor-toolbar";
    const playButton = doc.createElement("button");
    playButton.type = "button";
    playButton.id = "result-play-caret";
    playButton.className = "button button-compact";
    playButton.setAttribute?.("data-playback-action", "caret");
    playButton.addEventListener?.("mousedown", (event) => event?.preventDefault?.());
    playButton.addEventListener?.("click", () => { void togglePlayback(surface); });
    const hint = doc.createElement("span");
    hint.className = "muted result-editor-hint";
    hint.textContent = labels.editHint;
    toolbar.append(playButton, hint);
    const editor = doc.createElement("textarea");
    editor.id = "result-editor";
    editor.className = "transcript-text result-editor";
    editor.value = draftTextOf(file);
    editor.spellcheck = false;
    editor.setAttribute?.("spellcheck", "false");
    editor.setAttribute?.("aria-label", labels.editorLabel);
    editor.addEventListener?.("input", () => {
      persistEditor(surface);
      syncEditControls();
    });
    editor.addEventListener?.("keydown", (event) => {
      if (event?.key === "Enter" && (event.ctrlKey || event.metaKey)) {
        event.preventDefault?.();
        void togglePlayback(surface);
      }
    });
    wrapper.append(toolbar, editor);
    surface.editor = editor;
    surface.playCaretButton = playButton;
    content.replaceChildren(wrapper, outputList());
    if (file?.selection) {
      editor.selectionStart = file.selection.start;
      editor.selectionEnd = file.selection.end;
    }
    surface.words = [];
    surface.wordByKey.clear();
    surface.activeKey = null;
    updateCaretButton(surface);
  }

  function renderResultContent(surface) {
    const content = surface.dom.content;
    if (!content) return;
    const labels = strings();
    content.className = "result-body transcript-scroll";
    if (surface.editing) {
      find?.setText(null);
      renderEditor(surface);
      syncEditControls();
      return;
    }
    surface.editor = null;
    surface.playCaretButton = null;
    const file = currentResultFile();
    const text = draftTextOf(file);
    const pre = doc.createElement("pre");
    pre.className = "transcript-text";
    const visible = file ? editedTimings(surface.ranges, file.edits) : [];
    renderTranscriptWords(pre, text, visible, { fileId: surface.fileId, strings: labels }, doc);
    content.replaceChildren(pre, outputList());
    find?.setText(pre);
    indexWords(surface);
    syncEditControls();
  }

  function playAtCaret(surface) {
    const editor = surface.editor;
    const file = currentResultFile();
    const text = editor ? editor.value : draftTextOf(file);
    const length = typeof text === "string" ? text.length : 0;
    const offset = editor && Number.isFinite(editor.selectionStart) ? editor.selectionStart : length;
    if (!surface.fileId || !surface.audioAvailable) {
      if (showToast) showToast(strings().noAudio);
      return Promise.resolve();
    }
    if (!length) return Promise.resolve();
    const time = caretTimeMs(file.transcript, surface.segments, Math.min(offset, length - 1), file.edits);
    if (time === null) {
      if (showToast) showToast(strings().noAudio);
      return Promise.resolve();
    }
    return playRange(surface, time);
  }

  function setEditing(enabled) {
    const surface = resultSurface;
    if (!currentResultFile() || enabled === surface.editing) return;
    if (!enabled) {
      persistEditor(surface);
      if (!media?.active && (surface.state === "playing" || surface.state === "paused")) void stopPlayback(surface);
      surface.editing = false;
      renderResultContent(surface);
      surface.activeKey = null;
      if (surface.state === "playing" || surface.state === "paused") highlight(surface, surface.positionMs);
      media?.updateSelection();
      updateBar(surface);
      return;
    }
    surface.editing = true;
    renderResultContent(surface);
    updateBar(surface);
    const editor = surface.editor;
    editor?.focus?.();
    if (editor?.selectionStart !== undefined) {
      const file = currentResultFile();
      const start = file?.selection?.start ?? 0;
      editor.selectionStart = start;
      editor.selectionEnd = file?.selection?.end ?? start;
    }
    media?.updateSelection();
  }

  function exportCurrentTxt() {
    const surface = resultSurface;
    const file = currentResultFile();
    if (!file) return Promise.resolve();
    persistEditor(surface);
    const text = draftTextOf(file);
    if (!text) return Promise.resolve();
    const existing = (Array.isArray(file.outputs) ? file.outputs : [])
      .map((item) => (typeof item?.path === "string" ? item.path : ""))
      .filter(Boolean);
    const name = exportTxtName(file.name || "", existing);
    return call("save_transcript_copy", { name, text }).then((savedName) => {
      if (savedName && showToast) showToast(strings().exported(savedName));
    }).catch((error) => {
      if (showToast) showToast(strings().exportFailed(String(error?.message ?? error)));
    });
  }

  function renderLiveContent(surface) {
    const content = surface.dom.content;
    if (!content) return;
    renderTranscriptWords(content, surface.transcript, surface.ranges, { fileId: surface.fileId, strings: strings() }, doc);
    indexWords(surface);
  }

  function applyLoadedSegments(surface, segments, page, fallback) {
    const duration = page.durationMs ?? page.duration_ms ?? 0;
    surface.durationMs = Number.isFinite(duration) && duration > 0 ? Math.trunc(duration) : surface.durationMs;
    let ranges = mapSegmentWords(surface.transcript, segments, surface.fileId, surface === resultSurface);
    if (!ranges.some(range => range.origin !== "fragment") && fallback?.length) {
      const words = mapSegmentWords(surface.transcript, segmentsFromLiveWords(surface.transcript, fallback), surface.fileId);
      if (words.length) ranges = words;
    }
    surface.modeText = ranges.some(range => range.origin !== "fragment") ? "" : strings().fragments;
    surface.ranges = ranges;
    surface.byStart = sortedByStart(ranges);
    surface.activeKey = null;
    surface.segments = Array.isArray(segments) ? segments : [];
    surface.audioAvailable = Boolean(surface.fileId) && (page.available !== false || ranges.length > 0);
    if (surface.kind === "result") {
      if (surface.editing) syncEditControls();
      else renderResultContent(surface);
      media?.updateSelection();
    } else renderLiveContent(surface);
    updateBar(surface);
    if (!surface.editing && surface.positionMs > 0) highlight(surface, surface.positionMs);
  }

  function loadPages(fileId, token, surface) {
    const segments = [];
    let offset = 0;
    let total = 0;
    let durationMs = 0;
    let available = false;
    let pages = 0;
    function next() {
      if (destroyed || token !== surface.loadToken) return Promise.resolve({ cancelled: true });
      return call("get_transcript_page", { fileId, offset, limit: TRANSCRIPT_PAGE_LIMIT }).then((raw) => {
        if (destroyed || token !== surface.loadToken) return { cancelled: true };
        const page = normalizeTranscriptPage(raw);
        segments.push(...page.segments);
        total = page.total;
        durationMs = page.duration_ms || durationMs;
        available = available || page.available;
        offset += page.segments.length;
        pages += 1;
        if (!page.segments.length || offset >= total || pages > 10000) {
          return { segments, total, duration_ms: durationMs, available };
        }
        return next();
      });
    }
    return next();
  }

  function resetSurface(surface) {
    surface.loadToken += 1;
    surface.requestId++;
    surface.words = [];
    surface.wordByKey.clear();
    surface.tabStop = null;
    surface.fileId = null;
    surface.transcript = "";
    surface.ranges = [];
    surface.byStart = [];
    surface.activeKey = null;
    surface.state = "stopped";
    surface.positionMs = 0;
    surface.error = "";
    surface.following = true;
    surface.durationMs = 0;
    surface.modeText = "";
    surface.editing = false;
    surface.editor = null;
    surface.playCaretButton = null;
    surface.segments = [];
    surface.audioAvailable = false;
    updateBar(surface);
  }

  function stopForClose(surface) {
    if (!surface.fileId) return;
    if (surface.state === "playing" || surface.state === "paused") {
      if (surface !== resultSurface || !media?.active) call("stop_playback").catch(() => {});
    }
  }

  function closeFilePlayback(fileId, discard = false) {
    if (!fileId) return;
    const args = discard ? { fileId, discard: true } : { fileId };
    call("close_playback", args).catch(() => {});
  }

  function renderFile(surface, index) {
    const file = surface.files[index];
    if (!file) return Promise.resolve();
    const token = ++surface.loadToken;
    surface.requestId++;
    surface.current = index;
    surface.fileId = file.fileId;
    surface.transcript = file.transcript;
    surface.untilMs = null;
    surface.starting = false;
    surface.expectedScroll = null;
    if (resultVisible) media?.open(file.fileId);
    surface.ranges = [];
    surface.byStart = [];
    surface.activeKey = null;
    surface.state = "stopped";
    surface.error = "";
    surface.following = true;
    surface.modeText = "";
    surface.durationMs = Number.isFinite(file.durationMs) ? file.durationMs : 0;
    surface.positionMs = file.fileId ? (surface.positions.get(file.fileId) ?? 0) : 0;
    surface.segments = Array.isArray(file.cached?.segments) ? file.cached.segments : [];
    surface.audioAvailable = Boolean(file.fileId) && file.cached?.available !== false && Boolean(file.cached);
    surface.editor = null;
    surface.playCaretButton = null;
    renderResultContent(surface);
    updateBar(surface);
    if (!file.fileId) return Promise.resolve();
    if (file.cached) {
      applyLoadedSegments(surface, file.cached.segments, file.cached, null);
      return Promise.resolve();
    }
    return loadPages(file.fileId, token, surface).then((loaded) => {
      if (!loaded || loaded.cancelled || token !== surface.loadToken) return;
      file.cached = loaded;
      applyLoadedSegments(surface, loaded.segments, loaded, null);
    }).catch(() => {
      if (token !== surface.loadToken) return;
      surface.modeText = strings().fragments;
      surface.audioAvailable = false;
      if (surface.kind === "result") {
        if (!surface.editing) renderResultContent(surface);
        else syncEditControls();
      } else renderLiveContent(surface);
      updateBar(surface);
    });
  }

  function populateFileSelect(surface) {
    const select = surface.dom.fileSelect;
    if (!select) return;
    const counts = new Map();
    for (const file of surface.files) counts.set(file.name, (counts.get(file.name) ?? 0) + 1);
    const options = surface.files.map((file, index) => {
      const option = doc.createElement("option");
      option.value = String(index);
      option.textContent = counts.get(file.name) > 1 ? `${index + 1}. ${file.name}` : file.name;
      option.selected = index === 0;
      return option;
    });
    if (typeof select.replaceChildren === "function") select.replaceChildren(...options);
    else select.textContent = surface.files.map((file) => file.name).join("\n");
    select.value = "0";
    if (surface.dom.filesWrap) surface.dom.filesWrap.hidden = surface.files.length <= 1;
  }

  function closeResult() {
    find?.setText(null);
    stopForClose(resultSurface);
    media?.close();
    const ids = new Set();
    if (resultSurface.fileId) ids.add(resultSurface.fileId);
    for (const file of resultSurface.files) if (file.fileId) ids.add(file.fileId);
    for (const fileId of ids) closeFilePlayback(fileId);
    resultSurface.loadToken += 1;
    resultSurface.files = [];
    resultSurface.current = 0;
    resultSurface.positions.clear();
    resetSurface(resultSurface);
    syncEditControls();
    if (resultSurface.dom.fileSelect && typeof resultSurface.dom.fileSelect.replaceChildren === "function") {
      resultSurface.dom.fileSelect.replaceChildren();
    }
    if (resultSurface.dom.filesWrap) resultSurface.dom.filesWrap.hidden = true;
  }

  function openResult(result) {
    closeResult();
    const files = Array.isArray(result?.files) ? result.files : [];
    resultSurface.files = files.map((file, index) => ({
      index,
      fileId: typeof file?.file_id === "string" && file.file_id ? file.file_id : null,
      transcript: typeof file?.transcript === "string" ? file.transcript : "",
      name: typeof file?.input_path === "string" && file.input_path
        ? (file.input_path.split(/[\\/]/).pop() || `Файл ${index + 1}`)
        : `Файл ${index + 1}`,
      outputs: Array.isArray(file?.outputs) ? file.outputs : [],
      durationMs: 0,
      cached: null,
      draft: null,
      edits: [],
      selection: null,
    }));
    resultSurface.current = 0;
    resultSurface.positions.clear();
    populateFileSelect(resultSurface);
    if (!resultSurface.files.length) return Promise.resolve();
    return renderFile(resultSurface, 0);
  }

  function selectFile(index) {
    const next = Number(index);
    if (!Number.isInteger(next) || next < 0 || next >= resultSurface.files.length) return Promise.resolve();
    if (next === resultSurface.current && resultSurface.fileId === resultSurface.files[next].fileId) return Promise.resolve();
    persistEditor(resultSurface);
    if (resultSurface.fileId) resultSurface.positions.set(resultSurface.fileId, resultSurface.positionMs);
    if (resultSurface.state === "playing" || resultSurface.state === "paused") {
      resultSurface.state = "stopped";
      resultSurface.requestId += 1;
      if (!media?.active) call("stop_playback").catch(() => {});
      updateBar(resultSurface);
      highlight(resultSurface, -1);
    }
    const select = resultSurface.dom.fileSelect;
    if (select) select.value = String(next);
    return renderFile(resultSurface, next);
  }

  function openLiveFinal({ fileId = null, text = "", words = null, durationMs = 0 } = {}) {
    closeLive();
    const surface = liveSurface;
    const token = ++surface.loadToken;
    surface.fileId = typeof fileId === "string" && fileId ? fileId : null;
    surface.transcript = typeof text === "string" ? text : "";
    surface.ranges = [];
    surface.byStart = [];
    surface.activeKey = null;
    surface.state = "stopped";
    surface.positionMs = 0;
    surface.error = "";
    surface.following = true;
    surface.durationMs = Number.isFinite(durationMs) && durationMs > 0 ? Math.trunc(durationMs) : 0;
    surface.modeText = "";
    if (surface.dom.note) {
      surface.dom.note.textContent = "";
      surface.dom.note.hidden = true;
    }
    renderLiveContent(surface);
    updateBar(surface);
    if (!surface.fileId) return Promise.resolve();
    return loadPages(surface.fileId, token, surface).then((loaded) => {
      if (!loaded || loaded.cancelled || token !== surface.loadToken) return;
      if (loaded.segments.some((segment) => segment.words?.length)) {
        applyLoadedSegments(surface, loaded.segments, loaded, words);
      } else {
        applyLoadedSegments(surface, segmentsFromLiveWords(surface.transcript, words, durationMs), { ...loaded, available: true }, words);
      }
    }).catch(() => {
      if (token !== surface.loadToken) return;
      applyLoadedSegments(surface, segmentsFromLiveWords(surface.transcript, words, durationMs), { available: true, duration_ms: durationMs }, words);
    });
  }

  function closeLive() {
    stopForClose(liveSurface);
    // A stopped Live entry is never stored in history; replace/evict it fully.
    if (liveSurface.fileId) closeFilePlayback(liveSurface.fileId, true);
    liveSurface.loadToken += 1;
    resetSurface(liveSurface);
    if (liveSurface.dom.note) {
      liveSurface.dom.note.textContent = "";
      liveSurface.dom.note.hidden = true;
    }
  }

  function liveAudioUnavailable() {
    closeLive();
    const note = liveSurface.dom.note;
    if (note) {
      note.textContent = strings().noAudio;
      note.hidden = false;
    }
  }

  function markError(surface, error) {
    surface.state = "error";
    surface.error = String(error?.message ?? error ?? "").trim() || "error";
    updateBar(surface);
  }

  function playRange(surface, startMs, options = {}) {
    if (!surface.fileId) return Promise.resolve();
    const position = Math.max(0, Math.trunc(startMs));
    surface.positionMs = position;
    surface.positions.set(surface.fileId, position);
    surface.untilMs = options.endMs ?? null;
    if (options.follow !== false) surface.following = true;
    surface.error = "";
    surface.state = "playing";
    surface.starting = true;
    updateBar(surface);
    highlight(surface, position);
    const requestId = ++surface.requestId;
    const transport = surface === resultSurface ? media : null;
    const start = () => {
      if (requestId !== surface.requestId || destroyed) return;
      if (transport?.active) return transport.play(position, options.endMs);
      const args = { fileId: surface.fileId, positionMs: position };
      if (options.endMs != null) args.endMs = options.endMs;
      return call("play_at", args);
    };
    return Promise.resolve(transport?.pending).then(start).then(() => {
      if (surface.requestId !== requestId) return;
      surface.starting = false;
      updateBar(surface);
    }).catch((error) => {
      if (surface.requestId !== requestId) return;
      surface.starting = false;
      markError(surface, error);
    });
  }

  function pausePlayback(surface) {
    const requestId = ++surface.requestId;
    surface.starting = false;
    if (surface === resultSurface && (media?.active || media?.pending)) {
      media.pause();
      surface.state = "paused";
      updateBar(surface);
      return Promise.resolve();
    }
    return call("pause_playback").then(() => {
      if (surface.requestId !== requestId) return;
      if (surface.state === "playing") surface.state = "paused";
      updateBar(surface);
    }).catch((error) => {
      if (surface.requestId === requestId) markError(surface, error);
    });
  }

  function togglePlayback(surface) {
    if (surface.state === "playing") return pausePlayback(surface);
    if (surface.state === "paused" && surface.untilMs > surface.positionMs) {
      return playRange(surface, surface.positionMs, { endMs: surface.untilMs });
    }
    if (surface.editing) return playAtCaret(surface);
    if (!surface.fileId) return Promise.resolve();
    const position = surface.positions.get(surface.fileId) ?? surface.positionMs ?? 0;
    return playRange(surface, surface.durationMs > 0 && position >= surface.durationMs ? 0 : position);
  }

  function stopPlayback(surface) {
    surface.untilMs = null;
    if (!surface.fileId) return Promise.resolve();
    surface.state = "stopped";
    surface.positionMs = 0;
    surface.positions.set(surface.fileId, 0);
    surface.error = "";
    updateBar(surface);
    highlight(surface, -1);
    const requestId = ++surface.requestId;
    if (surface === resultSurface && (media?.active || media?.pending)) {
      media.stop();
      return Promise.resolve();
    }
    return call("stop_playback").catch((error) => {
      if (surface.requestId === requestId) markError(surface, error);
    });
  }

  function seekTo(surface, positionMs) {
    if (!surface.fileId) return Promise.resolve();
    const max = surface.durationMs > 0 ? surface.durationMs : Number.MAX_SAFE_INTEGER;
    const position = Math.max(0, Math.min(max, Math.round(Number(positionMs) || 0)));
    if (surface === resultSurface && media?.active) {
      surface.following = true;
      media.seek(position);
      return Promise.resolve();
    }
    return playRange(surface, position);
  }

  function followBack(surface) {
    surface.following = true;
    updateBar(surface);
    const active = activeWordElement(surface);
    if (active) scrollWordIntoView(surface, active);
  }

  function rebindSource(surface) {
    if (!surface.fileId) return Promise.resolve();
    const { fileId, loadToken } = surface;
    return call("plugin:dialog|open", { options: { multiple: false, directory: false } }).then((path) => {
      if (!path || typeof path !== "string" || loadToken !== surface.loadToken) return;
      return call("rebind_playback_source", { fileId, path }).then(() => {
        if (loadToken !== surface.loadToken) return;
        surface.error = "";
        if (surface.state === "error") surface.state = "stopped";
        updateBar(surface);
        if (surface === resultSurface && resultVisible) media?.open(fileId);
        if (showToast) showToast(strings().rebindDone);
      });
    }).catch((error) => {
      if (loadToken !== surface.loadToken) return;
      markError(surface, error);
      reportError(error);
    });
  }

  function handlePosition(payload, fromVideo = false) {
    if (!payload || typeof payload !== "object") return false;
    const fileId = payload.file_id;
    if (typeof fileId !== "string" || !fileId) return false;
    const surface = surfaces.find((item) => item.fileId === fileId);
    if (!surface || (surface === resultSurface && (!resultVisible || (!fromVideo && media?.active)))) return false;
    const previousState = surface.state;
    const position = Number.isFinite(payload.position_ms)
      ? Math.max(0, Math.round(payload.position_ms))
      : surface.positionMs;
    surface.positionMs = position;
    surface.positions.set(fileId, position);
    const state = payload.state;
    if (state === "error") {
      surface.state = "error";
      surface.error = typeof payload.error === "string" && payload.error ? payload.error : (surface.error || "error");
    } else if (state === "playing" || state === "paused" || state === "stopped" || state === "ended") {
      if (state === "ended") {
        surface.state = "stopped";
        if (surface.durationMs > 0) surface.positionMs = Math.min(surface.positionMs, surface.durationMs);
      } else {
        surface.state = state;
      }
      if (state !== "stopped") surface.error = "";
    }
    if (previousState === surface.state && !surface.error && !surface.starting) updatePosition(surface);
    else updateBar(surface);
    if (surface.state === "error" || surface.state === "playing" || surface.state === "paused") {
      highlight(surface, surface.positionMs);
    } else if (surface.state === "stopped") {
      highlight(surface, -1);
    }
    return true;
  }

  function handleWordClick(surface, event) {
    const target = event?.target;
    const word = closestByClass(target, "transcript-word") ?? closestByClass(target, "transcript-fragment");
    if (!word || !surface.fileId) return;
    if (closestByClass(word, "transcript-text") === null && !surface.dom.content?.contains?.(word)) return;
    const selection = typeof win?.getSelection === "function" ? win.getSelection() : null;
    if (selection && String(selection.toString?.() ?? "").trim()) return;
    const startMs = Number(attributeOf(word, "data-start-ms"));
    if (!Number.isFinite(startMs)) return;
    void playRange(surface, startMs);
  }

  function handleWordKeydown(surface, event) {
    const key = event?.key;
    if (!key) return;
    const target = event.target;
    const word = closestByClass(target, "transcript-word") ?? closestByClass(target, "transcript-fragment");
    if (key === "Enter" || key === " ") {
      if (!word) return;
      event.preventDefault?.();
      const startMs = Number(attributeOf(word, "data-start-ms"));
      if (Number.isFinite(startMs)) void playRange(surface, startMs);
      return;
    }
    if (key !== "ArrowRight" && key !== "ArrowLeft") return;
    const words = surface.words;
    if (!words.length) return;
    let index = words.indexOf(word);
    if (index < 0) index = words.indexOf(activeWordElement(surface));
    if (index < 0) index = key === "ArrowRight" ? -1 : words.length;
    const next = Math.max(0, Math.min(words.length - 1, index + (key === "ArrowRight" ? 1 : -1)));
    event.preventDefault?.();
    const element = words[next];
    moveTabStop(surface, element);
    element.focus?.();
    scrollWordIntoView(surface, element);
  }

  function handleSeekKey(surface, event) {
    const key = event?.key;
    if (!key) return;
    const seek = surface.seek;
    const current = Number(seek?.value ?? surface.positionMs) || 0;
    const max = surface.durationMs > 0 ? surface.durationMs : Number(seek?.max ?? 0) || 0;
    let next;
    if (key === "ArrowLeft") next = Math.max(0, current - SEEK_KEY_STEP_MS);
    else if (key === "ArrowRight") next = max > 0 ? Math.min(max, current + SEEK_KEY_STEP_MS) : current + SEEK_KEY_STEP_MS;
    else if (key === "Home") next = 0;
    else if (key === "End") next = max;
    else return;
    event.preventDefault?.();
    if (seek) seek.value = String(next);
    void seekTo(surface, next);
  }

  function bindSurface(surface) {
    const clean = (target, type, handler) => {
      if (!target || typeof target.addEventListener !== "function") return;
      target.addEventListener(type, handler);
      cleanups.push(() => target.removeEventListener?.(type, handler));
    };
    const { dom } = surface;
    if (surface.toggle) clean(surface.toggle, "click", () => void togglePlayback(surface));
    if (surface.stop) clean(surface.stop, "click", () => void stopPlayback(surface));
    if (surface.follow) clean(surface.follow, "click", () => followBack(surface));
    if (surface.rebind) clean(surface.rebind, "click", () => void rebindSource(surface));
    if (surface.seek) {
      clean(surface.seek, "input", () => {
        const value = Number(surface.seek.value);
        if (!Number.isFinite(value)) return;
        if (surface === resultSurface && media?.active) { void seekTo(surface, value); return; }
        surface.positionMs = Math.max(0, Math.round(value));
        if (surface.fileId) surface.positions.set(surface.fileId, surface.positionMs);
        updateBar(surface);
        highlight(surface, surface.positionMs);
      });
      clean(surface.seek, "change", () => {
        const value = Number(surface.seek.value);
        if (Number.isFinite(value)) void seekTo(surface, value);
      });
      clean(surface.seek, "keydown", (event) => handleSeekKey(surface, event));
    }
    if (dom.content) {
      // Chromium suppresses drag selection starting on a focusable span,
      // including tabindex="-1". Let the native mouse selection start, then
      // restore the roving keyboard target without moving focus or the caret.
      clean(dom.content, "mousedown", (event) => {
        if (event.button !== 0) return;
        const word = event.target.closest?.("[data-start-ms]");
        if (!word) return;
        // A click inside a previous selection otherwise only deselects it
        // in WebKitGTK. Keep Shift extension and multi-click selection native.
        if (!event.shiftKey && event.detail === 1) {
          const selection = win.getSelection();
          if (!selection.isCollapsed && dom.content.contains(selection.anchorNode)) selection.removeAllRanges();
        }
        word.removeAttribute("tabindex");
        win.requestAnimationFrame(() => word.setAttribute("tabindex", surface.tabStop === word ? "0" : "-1"));
      });
      clean(dom.content, "click", (event) => handleWordClick(surface, event));
      clean(dom.content, "keydown", (event) => handleWordKeydown(surface, event));
    }
    if (surface === resultSurface && dom.bar) {
      // The window can resize after fullscreenchange. Reposition a paused
      // word too, without overriding manual scroll or an active search.
      const follow = () => followActiveWord(surface, activeWordElement(surface));
      clean(doc, "fullscreenchange", follow);
      clean(win, "resize", follow);
      clean(dom.bar, "mousedown", (event) => {
        if (String(event?.target?.tagName || "").toUpperCase() !== "INPUT") event?.preventDefault?.();
      });
    }
    if (dom.scroller) {
      const manual = () => {
        if (!surface.fileId) return;
        if (surface.following) {
          surface.following = false;
          updateBar(surface);
        }
      };
      clean(dom.scroller, "wheel", manual);
      clean(dom.scroller, "touchmove", manual);
      clean(dom.scroller, "scroll", () => {
        if (surface === resultSurface && findScrollTop !== null) {
          const expected = findScrollTop;
          findScrollTop = null;
          if (dom.scroller.scrollTop === expected) return;
        }
        const expected = surface.expectedScroll;
        surface.expectedScroll = null;
        if (expected !== dom.scroller.scrollTop) manual();
      });
    }
  }

  bindSurface(resultSurface);
  bindSurface(liveSurface);
  if (resultSurface.dom.editToggle) {
    const toggle = resultSurface.dom.editToggle;
    const handler = () => setEditing(!resultSurface.editing);
    toggle.addEventListener?.("click", handler);
    cleanups.push(() => toggle.removeEventListener?.("click", handler));
  }
  if (resultSurface.dom.exportTxt) {
    const exportButton = resultSurface.dom.exportTxt;
    const handler = () => void exportCurrentTxt();
    exportButton.addEventListener?.("click", handler);
    cleanups.push(() => exportButton.removeEventListener?.("click", handler));
  }
  if (resultSurface.dom.fileSelect) {
    const select = resultSurface.dom.fileSelect;
    const handler = () => void selectFile(Number(select.value));
    select.addEventListener?.("change", handler);
    cleanups.push(() => select.removeEventListener?.("change", handler));
  }
  syncEditControls();

  function setPage(page) {
    if (page !== "live" && (liveSurface.state === "playing" || liveSurface.state === "paused")) void stopPlayback(liveSurface);
    if (resultVisible === (page === "result")) return;
    resultVisible = page === "result";
    if (resultVisible) {
      media?.open(resultSurface.fileId);
      return;
    }
    persistEditor(resultSurface);
    stopForClose(resultSurface);
    resultSurface.requestId++;
    resultSurface.starting = false;
    resultSurface.state = "stopped";
    media?.close();
    highlight(resultSurface, -1);
    updateBar(resultSurface);
  }
  const hide = () => setPage(null);
  win?.addEventListener?.("pagehide", hide);
  cleanups.push(() => win?.removeEventListener?.("pagehide", hide));

  function localize() {
    find?.localize();
    media?.localize();
    syncEditControls();
    const labels = strings();
    const fileLabel = resultSurface.dom.filesWrap?.querySelector("label span");
    if (fileLabel) fileLabel.textContent = labels.file;
    resultSurface.dom.fileSelect?.setAttribute("aria-label", labels.resultFile);
    const keep = doc.querySelector("#keep-imported-audio-row span:last-child");
    if (keep) keep.textContent = labels.keepSource;
    for (const surface of surfaces) {
      if (surface.modeText) surface.modeText = labels.fragments;
      for (const word of surface.words) {
        const fragment = word.classList.contains("transcript-fragment");
        word.setAttribute("aria-label", fragment ? `${labels.fragmentLabel}: ${word.textContent}` : labels.wordLabel(word.textContent));
      }
      updateBar(surface);
    }
  }
  localize();

  if (typeof listen === "function") {
    try {
      const result = listen("playback-position", ({ payload }) => handlePosition(payload));
      Promise.resolve(result).then((fn) => {
        if (typeof fn !== "function") return;
        if (destroyed) fn();
        else unlistenPosition = fn;
      }).catch(() => {});
    } catch { /* ignore listener failures */ }
  }

  return {
    openResult,
    selectFile,
    closeResult,
    toggleEdit() { setEditing(!resultSurface.editing); },
    playAtCaret() { return playAtCaret(resultSurface); },
    exportTxt() { return exportCurrentTxt(); },
    localize,
    setPage,
    openLiveFinal,
    closeLive,
    liveAudioUnavailable,
    handlePosition,
    discardResults(results) {
      const ids = new Set();
      for (const result of Array.isArray(results) ? results : []) {
        for (const file of Array.isArray(result?.files) ? result.files : []) {
          if (typeof file?.file_id === "string" && file.file_id) ids.add(file.file_id);
        }
      }
      for (const fileId of ids) {
        if (liveSurface.fileId === fileId) { closeLive(); continue; }
        if (resultSurface.fileId === fileId) {
          stopForClose(resultSurface);
          media?.close();
          resultSurface.requestId++;
          resultSurface.fileId = null;
          resultSurface.audioAvailable = false;
          resultSurface.state = "stopped";
          highlight(resultSurface, -1);
          updateBar(resultSurface);
        }
        for (const file of resultSurface.files) if (file.fileId === fileId) file.fileId = null;
        closeFilePlayback(fileId, true);
      }
    },
    state(name = "result") {
      return surfaceState(name === "live" ? liveSurface : resultSurface);
    },
    destroy() {
      destroyed = true;
      stopForClose(resultSurface);
      stopForClose(liveSurface);
      media?.destroy();
      while (cleanups.length) cleanups.pop()();
      if (typeof unlistenPosition === "function") { try { unlistenPosition(); } catch { /* ignore */ } }
      unlistenPosition = null;
    },
  };
}
