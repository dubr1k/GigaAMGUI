import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import {
  TRANSCRIPT_PAGE_LIMIT,
  mapSegmentWords,
  activeRangeAt,
  activeWordAt,
  renderTranscriptWords,
  normalizeTranscriptPage,
  segmentsFromLiveWords,
  formatPlaybackTime,
  playbackErrorText,
  isNoDeviceError,
  caretTimeMs,
  exportTxtName,
  setupTranscript,
} from "../desktop/ui/transcript.js";
import { createTranscriptFixture } from "./desktop_dom_fixture.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const INDEX_HTML = fs.readFileSync(path.join(ROOT, "desktop/ui/index.html"), "utf8");
const STYLES_CSS = fs.readFileSync(path.join(ROOT, "desktop/ui/styles.css"), "utf8");

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function wordsFor(text, entries) {
  let cursor = 0;
  return entries.map(([word, start_ms, end_ms, origin = "asr"]) => {
    const from = text.indexOf(word, cursor);
    assert.notEqual(from, -1, `word ${word} must exist`);
    cursor = from + word.length;
    return { from_utf16: from, to_utf16: from + word.length, start_ms, end_ms, origin };
  });
}

const TRANSCRIPT = "Да, да, встречаемся в пять";
const SEGMENTS = [
  {
    id: 0, text: TRANSCRIPT, start_ms: 0, end_ms: 3000, speaker: "SPEAKER_0",
    words: wordsFor(TRANSCRIPT, [["Да", 300, 510], ["да", 950, 1150], ["пять", 2100, 2400]]),
  },
];

function harness({ pages = {}, playImpl = null, download = null } = {}) {
  const fixture = createTranscriptFixture();
  const calls = [];
  const listeners = new Map();
  const toast = [];
  const invoke = async (command, args) => {
    calls.push({ command, args });
    if (command === "get_transcript_page") {
      if (typeof pages === "function") return pages(args);
      if (pages[args.fileId] !== undefined) return pages[args.fileId](args);
      return { segments: [], total: 0, duration_ms: 0, available: false };
    }
    if (command === "play_at" && playImpl) return playImpl(args);
    if (command === "save_transcript_copy" && download) return download(args.name, args.text);
    if (command === "plugin:dialog|open") return "/original/meeting.wav";
    return undefined;
  };
  const controller = setupTranscript({
    document: fixture.doc,
    window: fixture.windowMock,
    invoke,
    listen: (name, handler) => {
      listeners.set(name, handler);
      return () => listeners.delete(name);
    },
    showToast: (message) => toast.push(message),
  });
  const emit = (payload) => listeners.get("playback-position")?.({ payload });
  return { ...fixture, calls, controller, emit, invoke, toast };
}

function twoFiles() {
  return {
    files: [
      {
        input_path: "/private/one/meeting.wav",
        transcript: TRANSCRIPT,
        outputs: [{ format: "txt", path: "/out/meeting.txt" }],
        file_id: "job-1-0",
      },
      {
        input_path: "/private/two/other.wav",
        transcript: "Другой файл",
        outputs: [{ format: "srt", path: "/out/other.srt" }],
        file_id: "job-1-1",
      },
    ],
  };
}

function pagesForTwoFiles() {
  return {
    "job-1-0": (args) => {
      if (args.offset === 0) {
        return { segments: SEGMENTS, total: 2, duration_ms: 3000, available: true };
      }
      return {
        segments: [{ id: 1, text: "Конец", start_ms: 2600, end_ms: 3000, words: [] }],
        total: 2, duration_ms: 3000, available: true,
      };
    },
    "job-1-1": () => ({
      segments: [{ id: 0, text: "Другой файл", start_ms: 0, end_ms: 1000, words: [] }],
      total: 1, duration_ms: 1000, available: false,
    }),
  };
}

test("second occurrence maps to 950 ms and pauses keep the highlight off", () => {
  const ranges = mapSegmentWords(TRANSCRIPT, SEGMENTS, "file-a");
  assert.equal(ranges.length, 3);
  const second = ranges[1];
  assert.equal(TRANSCRIPT.slice(second.from, second.to), "да");
  assert.equal(second.startMs, 950);
  const sorted = [...ranges].sort((a, b) => a.startMs - b.startMs);
  assert.equal(activeRangeAt(sorted, 0), null);
  assert.equal(activeRangeAt(sorted, 300).wordIndex, 0);
  assert.equal(activeRangeAt(sorted, 950).wordIndex, 1);
  assert.equal(activeRangeAt(sorted, 1149).wordIndex, 1);
  assert.equal(activeRangeAt(sorted, 1150), null);
  assert.equal(activeRangeAt(sorted, 1800), null);
  assert.equal(activeRangeAt(sorted, 2100).wordIndex, 2);
  assert.equal(activeRangeAt(sorted, 2400), null);
  const words = SEGMENTS[0].words;
  assert.equal(activeWordAt(words, 950), 1);
  assert.equal(activeWordAt(words, 1150), null);
});

test("rendering keeps the exact original text including one line and surrogate pairs", () => {
  const fixture = createTranscriptFixture();
  const pre = fixture.doc.createElement("pre");
  const ranges = mapSegmentWords(TRANSCRIPT, SEGMENTS, "file-a");
  renderTranscriptWords(pre, TRANSCRIPT, ranges, { fileId: "file-a" }, fixture.doc);
  assert.equal(pre.textContent, TRANSCRIPT);
  const spans = pre.querySelectorAll(".transcript-word");
  assert.equal(spans.length, 3);
  assert.equal(spans[1].textContent, "да");
  assert.equal(spans[1].getAttribute("data-start-ms"), "950");
  assert.equal(spans[1].getAttribute("data-file-id"), "file-a");
  assert.equal(pre.querySelectorAll(".transcript-paragraph").length, 1);

  const emojiText = "🎙 Да, да\n\n[SPEAKER_0] пять";
  const emojiWords = wordsFor(emojiText, [["да", 950, 1150], ["пять", 2100, 2400]]);
  const emojiSegments = [{ id: 0, text: emojiText, start_ms: 0, end_ms: 3000, words: emojiWords }];
  const emojiRanges = mapSegmentWords(emojiText, emojiSegments, "file-b");
  const container = fixture.doc.createElement("pre");
  renderTranscriptWords(container, emojiText, emojiRanges, { fileId: "file-b" }, fixture.doc);
  assert.equal(container.textContent, emojiText);
  const emojiSpans = container.querySelectorAll(".transcript-word");
  assert.deepEqual(emojiSpans.map((span) => span.textContent), ["да", "пять"]);
  assert.equal(emojiSpans[0].getAttribute("data-start-ms"), "950");
  assert.equal(container.querySelectorAll(".transcript-paragraph").length, 2);
});

test("page validation drops invalid words and preserves speaker/language fields", () => {
  const page = normalizeTranscriptPage({
    segments: [{
      id: 3, text: "да", start_ms: 10, end_ms: 20, speaker: "SPEAKER_UNKNOWN", language: "ru",
      words: [
        { from_utf16: 0, to_utf16: 2, start_ms: 10, end_ms: 20, origin: "asr" },
        { from_utf16: 0, to_utf16: 9, start_ms: 0, end_ms: 10, origin: "asr" },
        { from_utf16: 1, to_utf16: 1, start_ms: 0, end_ms: 10, origin: "asr" },
        { from_utf16: 0, to_utf16: 2, start_ms: 0, end_ms: 5, origin: "weird" },
      ],
    }],
    total: 4, duration_ms: 310.4, available: true,
  });
  assert.equal(page.total, 4);
  assert.equal(page.duration_ms, 310);
  assert.equal(page.available, true);
  const [segment] = page.segments;
  assert.equal(segment.speaker, "SPEAKER_UNKNOWN");
  assert.equal(segment.language, "ru");
  assert.equal(segment.words.length, 2);
  assert.equal(segment.words[1].origin, "asr");
  assert.equal(normalizeTranscriptPage({ segments: [], total: 0, duration_ms: 0, available: false }).available, false);
});

test("live WordInfo fallback maps seconds to milliseconds", () => {
  const segments = segmentsFromLiveWords("Да, да, в пять", [
    { word: "Да", start: 0.3, end: 0.51 },
    { word: "да", start: 0.95, end: 1.15 },
    { word: "пять", start: 2.1, end: 2.4 },
  ], 3000);
  assert.equal(segments.length, 1);
  const ranges = mapSegmentWords("Да, да, в пять", segments, "live-1");
  assert.equal(ranges.length, 3);
  assert.equal(ranges[1].startMs, 950);
  assert.equal(ranges[1].endMs, 1150);
  assert.equal("Да, да, в пять".slice(ranges[1].from, ranges[1].to), "да");
});

test("result page loads pages, keeps exports exact, plays a clicked word and highlights positions", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  await h.controller.openResult(twoFiles());
  await flush();
  await flush();

  assert.equal(h.filesWrap.hidden, false);
  const options = h.fileSelect.querySelectorAll("option");
  assert.equal(options.length, 2);
  assert.equal(options[0].textContent, "meeting.wav");
  assert.equal(h.fileSelect.value, "0");
  const pageCalls = h.calls.filter((call) => call.command === "get_transcript_page");
  assert.deepEqual(pageCalls.map((call) => call.args.offset), [0, 1]);
  assert.equal(pageCalls[0].args.limit, TRANSCRIPT_PAGE_LIMIT);
  assert.equal(pageCalls[0].args.fileId, "job-1-0");

  const pre = h.resultContent.querySelector("pre");
  assert.equal(pre.textContent, TRANSCRIPT);
  const listItems = h.resultContent.querySelectorAll("ul li");
  assert.deepEqual(listItems.map((item) => item.textContent), ["/out/meeting.txt"]);
  const words = h.resultContent.querySelectorAll(".transcript-word");
  assert.equal(words.length, 3);
  assert.equal(words[1].textContent, "да");
  assert.equal(h.resultBar.bar.hidden, false);
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "stopped");

  const second = h.resultContent.querySelectorAll(".transcript-word")[1];
  second.dispatch("click");
  await flush();
  const playCall = h.calls.find((call) => call.command === "play_at");
  assert.deepEqual(playCall.args, { fileId: "job-1-0", positionMs: 950 });
  assert.equal(second.classList.contains("active"), true);
  assert.equal(second.getAttribute("data-active"), "true");
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "playing");
  assert.equal(h.resultBar.position.textContent, "0:00 / 0:03");

  // Playback moves highlight with the position and stops highlighting in silence.
  await flush();
  h.emit({ file_id: "job-1-0", position_ms: 300, state: "playing" });
  assert.equal(words[0].classList.contains("active"), true);
  assert.equal(words[1].classList.contains("active"), false);
  h.emit({ file_id: "job-1-0", position_ms: 1800, state: "playing" });
  assert.equal(words.some((word) => word.classList.contains("active")), false);
  h.emit({ file_id: "job-1-0", position_ms: 2150, state: "paused" });
  assert.equal(words[2].classList.contains("active"), true);
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "paused");

  // Stale events for another file are ignored.
  h.emit({ file_id: "job-9-9", position_ms: 950, state: "playing" });
  assert.equal(words[2].classList.contains("active"), true);

  h.resultBar.toggle.dispatch("click");
  await flush();
  assert.equal(h.calls.some((call) => call.command === "pause_playback"), false);
  // paused -> toggle resumes at the current position
  const resume = h.calls.filter((call) => call.command === "play_at").at(-1);
  assert.deepEqual(resume.args, { fileId: "job-1-0", positionMs: 2150 });
  await flush();
  h.emit({ file_id: "job-1-0", position_ms: 2150, state: "playing" });
  h.resultBar.toggle.dispatch("click");
  await flush();
  assert.equal(h.calls.some((call) => call.command === "pause_playback"), true);
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "paused");

  h.resultBar.stop.dispatch("click");
  await flush();
  assert.equal(h.calls.some((call) => call.command === "stop_playback"), true);
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "stopped");
  assert.equal(h.resultBar.position.textContent, "0:00 / 0:03");
});

test("keyboard seek works with End, Home and ArrowLeft and highlights on failed audio device", async () => {
  let failure = "no output device found";
  const h = harness({
    pages: pagesForTwoFiles(),
    playImpl: async () => { if (failure) throw new Error(failure); },
  });
  await h.controller.openResult(twoFiles());
  await flush();

  const seek = h.resultBar.seek;
  assert.equal(seek.max, "3000");
  seek.value = "1200";
  seek.dispatch("keydown", { key: "ArrowLeft" });
  await flush();
  let lastPlay = h.calls.filter((call) => call.command === "play_at").at(-1);
  assert.equal(lastPlay.args.positionMs, 200);
  seek.dispatch("keydown", { key: "End" });
  await flush();
  lastPlay = h.calls.filter((call) => call.command === "play_at").at(-1);
  assert.equal(lastPlay.args.positionMs, 3000);
  seek.dispatch("keydown", { key: "Home" });
  await flush();
  lastPlay = h.calls.filter((call) => call.command === "play_at").at(-1);
  assert.equal(lastPlay.args.positionMs, 0);

  // Seek to the second word while the device fails: the word stays highlighted
  // and the status explicitly reports the missing device.
  seek.value = "950";
  seek.dispatch("change");
  await flush();
  await flush();
  const words = h.resultContent.querySelectorAll(".transcript-word");
  assert.equal(words[1].classList.contains("active"), true);
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "error");
  assert.match(h.resultBar.status.textContent, /устройство воспроизведения|no playback device/);
  assert.equal(h.resultBar.rebind.hidden, true);

  failure = "source_unavailable";
  h.resultBar.toggle.dispatch("click");
  await flush();
  assert.match(h.resultBar.status.textContent, /Выберите исходный файл/);
  assert.equal(h.resultBar.rebind.hidden, false);

  // Rebind chooses the original file through the dialog.
  h.resultBar.rebind.dispatch("click");
  await flush();
  await flush();
  const rebind = h.calls.find((call) => call.command === "rebind_playback_source");
  assert.deepEqual(rebind.args, { fileId: "job-1-0", path: "/original/meeting.wav" });
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "stopped");

  // A successful retry clears the error.
  failure = null;
  h.resultBar.toggle.dispatch("click");
  await flush();
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "playing");
  assert.equal(h.resultBar.status.textContent, "Воспроизведение");
});

test("keyboard arrows move between words and Enter or Space plays the focused word", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  await h.controller.openResult(twoFiles());
  await flush();
  const words = h.resultContent.querySelectorAll(".transcript-word");
  words[0].dispatch("keydown", { key: "ArrowRight" });
  assert.equal(h.doc.activeElement, words[1]);
  assert.equal(words[1].getAttribute("tabindex"), "0");
  words[1].dispatch("keydown", { key: "Enter" });
  await flush();
  assert.deepEqual(h.calls.filter((call) => call.command === "play_at").at(-1).args, { fileId: "job-1-0", positionMs: 950 });
  words[1].dispatch("keydown", { key: "ArrowLeft" });
  assert.equal(h.doc.activeElement, words[0]);
  words[0].dispatch("keydown", { key: " " });
  await flush();
  assert.deepEqual(h.calls.filter((call) => call.command === "play_at").at(-1).args, { fileId: "job-1-0", positionMs: 300 });
});

test("missing word timings switch to fragment mode while text and playback stay", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  await h.controller.openResult(twoFiles());
  await flush();
  h.fileSelect.value = "1";
  h.fileSelect.dispatch("change");
  await flush();
  await flush();
  assert.equal(h.resultContent.querySelector("pre").textContent, "Другой файл");
  assert.deepEqual(h.resultContent.querySelectorAll("ul li").map((item) => item.textContent), ["/out/other.srt"]);
  assert.equal(h.resultContent.querySelectorAll(".transcript-word").length, 0);
  const fragments = h.resultContent.querySelectorAll(".transcript-fragment");
  assert.equal(fragments.length, 1);
  assert.equal(h.resultBar.mode.textContent, "По фрагментам");
  assert.equal(h.resultBar.bar.hidden, false);
  const pageCall = h.calls.filter((call) => call.command === "get_transcript_page").at(-1);
  assert.equal(pageCall.args.fileId, "job-1-1");

  // Fragment click seeks to the fragment start (no guessed word offsets).
  fragments[0].dispatch("click");
  await flush();
  const playCall = h.calls.filter((call) => call.command === "play_at").at(-1);
  assert.deepEqual(playCall.args, { fileId: "job-1-1", positionMs: 0 });
});

test("separate position per file survives switching and switching back", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  await h.controller.openResult(twoFiles());
  await flush();
  await flush();
  const words = h.resultContent.querySelectorAll(".transcript-word");
  words[1].dispatch("click"); // 950 ms on job-1-0
  await flush();
  h.emit({ file_id: "job-1-0", position_ms: 950, state: "paused" });
  h.fileSelect.value = "1";
  h.fileSelect.dispatch("change");
  await flush();
  await flush();
  assert.equal(h.controller.state().fileId, "job-1-1");
  assert.equal(h.controller.state().positionMs, 0);
  assert.equal(h.resultBar.position.textContent, "0:00 / 0:01");
  h.emit({ file_id: "job-1-1", position_ms: 400, state: "paused" });
  h.fileSelect.value = "0";
  h.fileSelect.dispatch("change");
  await flush();
  await flush();
  assert.equal(h.controller.state().fileId, "job-1-0");
  assert.equal(h.controller.state().positionMs, 950);
  assert.equal(h.resultBar.position.textContent, "0:00 / 0:03");
  // cached pages avoid another get_transcript_page for the reopened file
  const pageCallsForFirst = h.calls.filter((call) => call.command === "get_transcript_page" && call.args.fileId === "job-1-0");
  assert.equal(pageCallsForFirst.length, 2);
});

test("manual scroll stops following until the back-to-playback button", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  await h.controller.openResult(twoFiles());
  await flush();
  await flush();
  h.emit({ file_id: "job-1-0", position_ms: 950, state: "playing" });
  assert.equal(h.resultBar.follow.hidden, true);
  h.resultContent.dispatch("wheel");
  assert.equal(h.resultBar.follow.hidden, false);
  assert.equal(h.controller.state().following, false);
  h.resultBar.follow.dispatch("click");
  assert.equal(h.resultBar.follow.hidden, true);
  assert.equal(h.controller.state().following, true);
});

test("file without id keeps text, hides playback, and single file still fills the select", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  const single = {
    files: [{
      input_path: "C:\\private\\voice.wav", transcript: TRANSCRIPT,
      outputs: [{ format: "txt", path: "C:\\out\\voice.txt" }],
    }],
  };
  await h.controller.openResult(single);
  await flush();
  assert.equal(h.resultContent.querySelector("pre").textContent, TRANSCRIPT);
  assert.deepEqual(h.resultContent.querySelectorAll("ul li").map((item) => item.textContent), ["C:\\out\\voice.txt"]);
  assert.equal(h.resultBar.bar.hidden, true);
  const options = h.fileSelect.querySelectorAll("option");
  assert.equal(options.length, 1);
  assert.match(options[0].textContent, /voice\.wav/);
  assert.equal(h.filesWrap.hidden, true);
  assert.equal(h.calls.some((call) => call.command === "get_transcript_page"), false);
});

test("closing a result releases audio without discarding history; eviction discards", async () => {
  const h = harness({ pages: pagesForTwoFiles() });
  await h.controller.openResult(twoFiles());
  await flush();
  await flush();
  h.controller.openResult(twoFiles());
  await flush();
  const closes = h.calls.filter((call) => call.command === "close_playback");
  assert.deepEqual(closes.map((call) => call.args), [{ fileId: "job-1-0" }, { fileId: "job-1-1" }]);
  h.calls.length = 0;
  h.controller.discardResults(twoFiles().files.map((file) => ({ files: [file] })));
  const discarded = h.calls.filter((call) => call.command === "close_playback");
  assert.deepEqual(discarded.map((call) => call.args), [
    { fileId: "job-1-0", discard: true },
    { fileId: "job-1-1", discard: true },
  ]);
});

test("error and no-device helpers and UI wiring are present", () => {
  assert.equal(isNoDeviceError("Не найдено устройство вывода звука"), true);
  assert.equal(isNoDeviceError("Не удалось открыть устройство вывода"), false);
  assert.match(playbackErrorText("Связь с устройством вывода звука потеряна"), /связь с устройством/i);
  assert.equal(isNoDeviceError("no output device"), true);
  assert.equal(isNoDeviceError("file not found"), false);
  assert.match(playbackErrorText("no output device"), /устройство воспроизведения/);
  assert.match(playbackErrorText("missing file"), /Исходник недоступен/);
  assert.equal(formatPlaybackTime(950), "0:00");
  assert.equal(formatPlaybackTime(1150), "0:01");
  assert.equal(formatPlaybackTime(3723000), "1:02:03");

  for (const id of ["result-file-select", "result-files", "playback-bar", "playback-toggle", "playback-stop", "playback-seek", "playback-position", "playback-status", "playback-mode", "playback-follow", "playback-rebind", "live-playback-bar", "live-playback-note", "keep-imported-audio-row", "keep-imported-audio"]) {
    assert.match(INDEX_HTML, new RegExp(`id="${id}"`), `index.html must contain #${id}`);
  }
  assert.match(INDEX_HTML, /data-playback-bar="live"/);
  assert.match(STYLES_CSS, /\.transcript-word[^{]*\.active|:is\(\.transcript-word, \.transcript-fragment\)\.active/);
  assert.match(STYLES_CSS, /\.playback-bar\[data-state="error"\]/);
});

test("caret mapping uses word timing only in unchanged text and falls back to the segment", () => {
  const text = "Первый. Второй. Третий.";
  const segments = [
    { id: 0, text: "Первый.", start_ms: 0, end_ms: 1000, words: [{ from_utf16: 0, to_utf16: 6, start_ms: 100, end_ms: 900, origin: "asr" }] },
    { id: 1, text: "Второй.", start_ms: 5000, end_ms: 6000, words: [{ from_utf16: 0, to_utf16: 6, start_ms: 5100, end_ms: 5900, origin: "asr" }] },
    { id: 2, text: "Третий.", start_ms: 9000, end_ms: 10000, words: [{ from_utf16: 0, to_utf16: 6, start_ms: 9100, end_ms: 9900, origin: "asr" }] },
  ];
  assert.equal(caretTimeMs(text, segments, 0), 100);
  assert.equal(caretTimeMs(text, segments, 10), 5100);
  assert.equal(caretTimeMs(text, segments, 2), 100);
  assert.equal(caretTimeMs(text, segments, 7), 0);
  const edits = [{ from: 8, to: 18, delta: 4 }];
  assert.equal(caretTimeMs(text, segments, 12, edits), 5000);
  assert.equal(caretTimeMs(text, segments, 21, edits), 9100);
  assert.equal(caretTimeMs("", [], 0), null);
});

test("export file names never reuse original outputs", () => {
  assert.equal(exportTxtName("/private/one/meeting.wav", ["/out/meeting.txt"]), "meeting-edited.txt");
  assert.equal(exportTxtName("meeting.wav", ["/out/meeting-edited.txt"]), "meeting-edited-2.txt");
  assert.equal(exportTxtName("C:\\work\\Утро!.mp3", []), "Утро!-edited.txt");
  assert.equal(exportTxtName("", []), "transcript-edited.txt");
});

test("edit mode plays from the caret, pauses, keeps focus, drafts per file and exports a new TXT", async () => {
  const downloads = [];
  const h = harness({
    pages: pagesForTwoFiles(),
    download: (name, text) => { downloads.push({ name, text }); return name; },
  });
  await h.controller.openResult(twoFiles());
  await flush();

  const toggle = h.resultPage.querySelector("#result-edit-toggle");
  const exportButton = h.resultPage.querySelector("#result-export-txt");
  assert.ok(toggle && exportButton);
  assert.equal(exportButton.disabled, false);
  toggle.click();
  const editor = h.resultContent.querySelector("#result-editor");
  assert.ok(editor, "edit mode renders a textarea");
  assert.equal(editor.value, TRANSCRIPT);
  assert.equal(toggle.getAttribute("aria-pressed"), "true");
  assert.equal(toggle.textContent, "Готово");
  assert.equal(h.doc.activeElement, editor);

  editor.selectionStart = 4;
  editor.selectionEnd = 4;
  h.calls.length = 0;
  editor.dispatch("click");
  assert.equal(h.calls.some((call) => call.command === "play_at"), false, "plain click never plays");
  editor.dispatch("keydown", { key: "Enter", ctrlKey: false, metaKey: false });
  assert.equal(h.calls.some((call) => call.command === "play_at"), false, "Enter alone never plays");

  const play = h.resultContent.querySelector("#result-play-caret");
  assert.ok(play);
  play.dispatch("mousedown");
  play.click();
  await flush();
  const playCall = h.calls.find((call) => call.command === "play_at");
  assert.deepEqual(playCall.args, { fileId: "job-1-0", positionMs: 950 });
  assert.equal(play.textContent, "❚❚ Пауза");
  assert.equal(h.doc.activeElement, editor, "editor focus is not taken by playback controls");

  const barToggle = h.resultBar.toggle;
  const down = barToggle.dispatch("mousedown");
  assert.equal(down.defaultPrevented, true, "bar mousedown keeps textarea focus");
  h.calls.length = 0;
  barToggle.click();
  await flush();
  assert.equal(h.calls.filter((call) => call.command === "pause_playback").length, 1);
  assert.equal(h.calls.some((call) => call.command === "play_at"), false);
  assert.equal(h.resultBar.bar.getAttribute("data-state"), "paused");

  h.calls.length = 0;
  editor.dispatch("keydown", { key: "Enter", ctrlKey: true, preventDefault() {} });
  await flush();
  assert.equal(h.calls.filter((call) => call.command === "play_at").length, 1);

  editor.value = "Верно, да, встречаемся в пять";
  editor.selectionStart = editor.selectionEnd = 5;
  editor.dispatch("input");
  editor.selectionStart = editor.selectionEnd = 7;
  await h.controller.playAtCaret();
  assert.equal(h.calls.filter(c => c.command === "play_at").at(-1).args.positionMs, 950);
  editor.value = "Отредактированный первый файл";
  editor.selectionStart = 13;
  editor.selectionEnd = 13;
  editor.dispatch("input");
  assert.equal(h.filesWrap.hidden, false);
  h.fileSelect.value = "1";
  h.fileSelect.dispatch("change");
  await flush();
  const editorTwo = h.resultContent.querySelector("#result-editor");
  assert.equal(editorTwo.value, "Другой файл");
  editorTwo.value = "Правка второго";
  editorTwo.dispatch("input");
  h.fileSelect.value = "0";
  h.fileSelect.dispatch("change");
  await flush();
  const editorBack = h.resultContent.querySelector("#result-editor");
  assert.equal(editorBack.value, "Отредактированный первый файл");
  assert.equal(editorBack.selectionStart, 13);
  assert.equal(h.calls.filter((call) => call.command === "stop_playback").length >= 1, true);

  await h.controller.exportTxt();
  await flush();
  assert.deepEqual(downloads, [{ name: "meeting-edited.txt", text: "Отредактированный первый файл" }]);
  assert.equal(twoFiles().files[0].transcript, TRANSCRIPT);
  assert.match(h.toast.at(-1), /meeting-edited\.txt/);

  toggle.click();
  assert.equal(h.resultContent.querySelector("#result-editor"), null);
  assert.equal(h.resultContent.querySelector(".transcript-text").textContent, "Отредактированный первый файл");
  assert.equal(toggle.getAttribute("aria-pressed"), "false");
  h.doc.documentElement.lang = "en";
  h.controller.localize();
  assert.equal(toggle.textContent, "Edit");
  assert.equal(exportButton.textContent, "Export TXT");

  h.doc.documentElement.lang = "ru";
  toggle.click();
  assert.equal(h.resultContent.querySelector("#result-editor").value, "Отредактированный первый файл");
  toggle.click();
});

test("bookmark edits: middle rewritten segment falls back and unavailable audio is reported", async () => {
  const pages = {
    "job-1-0": (args) => {
      if (args.offset === 0) {
        return {
          segments: [
            { id: 0, text: "Первый.", start_ms: 0, end_ms: 1000, words: [{ from_utf16: 0, to_utf16: 6, start_ms: 0, end_ms: 900, origin: "asr" }] },
            { id: 1, text: "Второй.", start_ms: 5000, end_ms: 6000, words: [] },
            { id: 2, text: "Третий.", start_ms: 9000, end_ms: 10000, words: [] },
          ],
          total: 1, duration_ms: 10000, available: true,
        };
      }
      return { segments: [], total: 1 };
    },
  };
  const h = harness({ pages });
  await h.controller.openResult({ files: [{ input_path: "/a/one.wav", transcript: "Первый. Второй. Третий.", outputs: [{ format: "txt", path: "/o/one.txt" }], file_id: "job-1-0" }] });
  await flush();
  h.controller.toggleEdit();
  const editor = h.resultContent.querySelector("#result-editor");
  editor.value = "Первый. Совсеминой. Третий.";
  editor.dispatch("input");
  editor.selectionStart = editor.value.indexOf("Совсеминой") + 3;
  h.calls.length = 0;
  h.controller.playAtCaret();
  await flush();
  assert.deepEqual(h.calls.find((call) => call.command === "play_at").args, { fileId: "job-1-0", positionMs: 5000 });
  assert.equal(h.resultContent.querySelector("#result-editor"), editor, "playback does not re-render the editor");
  h.controller.closeResult();
  await flush();

  const unavailable = harness({ pages: { "job-1-0": () => ({ segments: [], total: 0, duration_ms: 0, available: false }) } });
  await unavailable.controller.openResult({ files: [{ input_path: "/a/one.wav", transcript: "Текст", outputs: [], file_id: "job-1-0" }] });
  await flush();
  unavailable.controller.toggleEdit();
  unavailable.calls.length = 0;
  unavailable.controller.playAtCaret();
  await flush();
  assert.equal(unavailable.calls.some((call) => call.command === "play_at"), false);
  assert.match(unavailable.toast.join(" "), /Звук не сохранялся/);
});
