import test from "node:test";
import assert from "node:assert/strict";
import { setupTranscript, mapSegmentWords, segmentsFromLiveWords } from "../desktop/ui/transcript.js";
import { createTranscriptFixture } from "./desktop_dom_fixture.mjs";

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

const LIVE_TEXT = "Да, да, встречаемся в пять";
const LIVE_WORDS_INFO = [
  { word: "Да", start: 0.3, end: 0.51, confidence: 0.9 },
  { word: "да", start: 0.95, end: 1.15, confidence: 0.9 },
  { word: "встречаемся", start: 1.4, end: 1.9, confidence: 0.9 },
  { word: "в", start: 1.95, end: 2.0, confidence: 0.9 },
  { word: "пять", start: 2.1, end: 2.4, confidence: 0.9 },
];

function livePage() {
  const words = [];
  let cursor = 0;
  for (const info of LIVE_WORDS_INFO) {
    const from = LIVE_TEXT.indexOf(info.word, cursor);
    assert.notEqual(from, -1);
    words.push({
      from_utf16: from, to_utf16: from + info.word.length,
      start_ms: Math.round(info.start * 1000), end_ms: Math.round(info.end * 1000), origin: "asr",
    });
    cursor = from + info.word.length;
  }
  return {
    segments: [{ id: 0, text: LIVE_TEXT, start_ms: 0, end_ms: 3000, words }],
    total: 1, duration_ms: 3000, available: true,
  };
}

function harness({ pageImpl = null, playImpl = null } = {}) {
  const fixture = createTranscriptFixture();
  const calls = [];
  const listeners = new Map();
  const toast = [];
  const invoke = async (command, args) => {
    calls.push({ command, args });
    if (command === "get_transcript_page") {
      if (pageImpl) return pageImpl(args);
      return livePage();
    }
    if (command === "play_at" && playImpl) return playImpl(args);
    return undefined;
  };
  const controller = setupTranscript({
    document: fixture.doc,
    window: fixture.windowMock,
    invoke,
    listen: (name, handler) => { listeners.set(name, handler); return () => listeners.delete(name); },
    showToast: (message) => toast.push(message),
  });
  const emit = (payload) => listeners.get("playback-position")?.({ payload });
  return { ...fixture, calls, controller, emit, invoke, toast };
}

test("stopped Live with audio loads words, keeps text exact and plays the second word", async () => {
  const h = harness();
  await h.controller.openLiveFinal({ fileId: "live-session-1", text: LIVE_TEXT, words: LIVE_WORDS_INFO });
  await flush();
  assert.equal(h.liveText.textContent, LIVE_TEXT);
  const spans = h.liveText.querySelectorAll(".transcript-word");
  assert.equal(spans.length, 5);
  assert.equal(spans[1].textContent, "да");
  assert.equal(spans[1].getAttribute("data-start-ms"), "950");
  assert.equal(h.liveBar.bar.hidden, false);
  assert.equal(h.liveBar.bar.getAttribute("data-state"), "stopped");
  const pageCall = h.calls.find((call) => call.command === "get_transcript_page");
  assert.deepEqual(pageCall.args, { fileId: "live-session-1", offset: 0, limit: 500 });

  spans[1].dispatch("click");
  await flush();
  const playCall = h.calls.find((call) => call.command === "play_at");
  assert.deepEqual(playCall.args, { fileId: "live-session-1", positionMs: 950 });
  assert.equal(spans[1].classList.contains("active"), true);
  assert.equal(h.liveBar.bar.getAttribute("data-state"), "playing");

  // Position events for the live surface move the highlight, and pauses clear it.
  h.emit({ file_id: "live-session-1", position_ms: 1450, state: "playing" });
  assert.equal(spans[2].classList.contains("active"), true);
  assert.equal(spans[1].classList.contains("active"), false);
  h.emit({ file_id: "live-session-1", position_ms: 2020, state: "playing" });
  assert.equal(spans.some((span) => span.classList.contains("active")), false);
  h.emit({ file_id: "live-other", position_ms: 950, state: "playing" });
  assert.equal(spans.some((span) => span.classList.contains("active")), false);
});

test("Live falls back to event words when the page has no word timings", async () => {
  const h = harness({
    pageImpl: () => ({ segments: [{ id: 0, text: LIVE_TEXT, start_ms: 0, end_ms: 3000, words: [] }], total: 1, duration_ms: 3000, available: false }),
  });
  await h.controller.openLiveFinal({ fileId: "live-session-2", text: LIVE_TEXT, words: LIVE_WORDS_INFO });
  await flush();
  assert.equal(h.liveText.textContent, LIVE_TEXT);
  const spans = h.liveText.querySelectorAll(".transcript-word");
  assert.equal(spans.length, 5);
  assert.equal(spans[1].getAttribute("data-start-ms"), "950");
  assert.equal(spans[1].getAttribute("data-origin"), "asr");

  const broken = harness({ pageImpl: () => { throw new Error("Истёк срок хранения"); } });
  await broken.controller.openLiveFinal({ fileId: "live-session-3", text: LIVE_TEXT, words: LIVE_WORDS_INFO });
  await flush();
  assert.equal(broken.liveText.textContent, LIVE_TEXT);
  assert.equal(broken.liveText.querySelectorAll(".transcript-word")[1].getAttribute("data-start-ms"), "950");
});

test("Live without saved audio keeps the text and explains that no audio was saved", async () => {
  const h = harness();
  await h.controller.openLiveFinal({ fileId: "live-session-4", text: LIVE_TEXT, words: LIVE_WORDS_INFO });
  await flush();
  h.liveText.querySelectorAll(".transcript-word")[1].dispatch("click");
  await flush();
  h.controller.liveAudioUnavailable();
  await flush();
  assert.equal(h.liveText.textContent, LIVE_TEXT);
  assert.equal(h.liveBar.bar.hidden, true);
  assert.equal(h.liveNote.hidden, false);
  assert.equal(h.liveNote.textContent, "Звук не сохранялся");
  const closes = h.calls.filter((call) => call.command === "close_playback");
  assert.deepEqual(closes.at(-1).args, { fileId: "live-session-4", discard: true });
  assert.equal(h.calls.some((call) => call.command === "stop_playback"), true);
});

test("replacing a stopped Live discards its registry entry and audio", async () => {
  const h = harness();
  await h.controller.openLiveFinal({ fileId: "live-first", text: LIVE_TEXT, words: LIVE_WORDS_INFO });
  await flush();
  await h.controller.openLiveFinal({ fileId: "live-second", text: "Новая запись", words: [] });
  await flush();
  const closes = h.calls.filter((call) => call.command === "close_playback");
  assert.deepEqual(closes[0].args, { fileId: "live-first", discard: true });
  assert.equal(h.liveText.textContent, "Новая запись");
  assert.equal(h.liveBar.bar.hidden, false);
  assert.equal(h.liveBar.bar.getAttribute("data-state"), "stopped");

  h.controller.closeLive();
  await flush();
  const lastClose = h.calls.filter((call) => call.command === "close_playback").at(-1);
  assert.deepEqual(lastClose.args, { fileId: "live-second", discard: true });
  assert.equal(h.liveBar.bar.hidden, true);
  assert.equal(h.controller.state("live").fileId, null);
});

test("Live playback events from another session do not touch the open result", async () => {
  const h = harness({ pageImpl: ({ fileId }) => (fileId === "job-1-0" ? {
    segments: [{ id: 0, text: LIVE_TEXT, start_ms: 0, end_ms: 3000, words: livePage().segments[0].words }],
    total: 1, duration_ms: 3000, available: true,
  } : { segments: [], total: 0, duration_ms: 0, available: false }) });
  await h.controller.openResult({
    files: [{ input_path: "/tmp/a.wav", transcript: LIVE_TEXT, outputs: [], file_id: "job-1-0" }],
  });
  await flush();
  h.emit({ file_id: "live-1", position_ms: 950, state: "playing" });
  assert.equal(h.controller.state("result").state, "stopped");
  assert.equal(h.resultContent.querySelectorAll(".transcript-word.active").length, 0);
  h.controller.closeResult();
  await flush();
  assert.equal(h.calls.filter((call) => call.command === "close_playback").at(-1).args.fileId, "job-1-0");
});

test("Live fallback mapping keeps exact offsets across newlines", () => {
  const text = "Первая фраза\nВторая фраза";
  const words = segmentsFromLiveWords(text, [
    { word: "Первая", start: 0.1, end: 0.5 },
    { word: "Вторая", start: 1.1, end: 1.5 },
  ]);
  const ranges = mapSegmentWords(text, words, "live-x");
  assert.equal(ranges.length, 2);
  assert.equal(text.slice(ranges[1].from, ranges[1].to), "Вторая");
  assert.equal(ranges[1].startMs, 1100);
});
