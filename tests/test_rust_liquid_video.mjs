import test from "node:test";
import assert from "node:assert/strict";
import { createTranscriptFixture } from "./desktop_dom_fixture.mjs";
import { editedTimings, selectedInterval } from "../desktop/ui/result-media.js";
import { mapSegmentWords, setupTranscript } from "../desktop/ui/transcript.js";

const source = "Да, да.\n\nЗдесь целый фрагмент.";
const segments = [
  { id: 0, text: "Да, да.", start_ms: 0, end_ms: 1500, words: [
    { from_utf16: 0, to_utf16: 2, start_ms: 100, end_ms: 500, origin: "asr" },
    { from_utf16: 4, to_utf16: 6, start_ms: 800, end_ms: 1250, origin: "asr" },
  ] },
  { id: 1, text: "Здесь целый фрагмент.", start_ms: 1800, end_ms: 3200, words: [] },
];
const ranges = mapSegmentWords(source, segments, "one");
const file = { transcript: source };

test("mixed word and segment timings play exactly the selected span", () => {
  assert.deepEqual(selectedInterval(file, ranges, 5, 6), { startMs: 800, endMs: 1250 });
  assert.deepEqual(selectedInterval(file, ranges, 5, 13), { startMs: 800, endMs: 3200 });
  assert.deepEqual(selectedInterval(file, ranges, 14, 17), { startMs: 1800, endMs: 3200 });
  assert.equal(selectedInterval(file, ranges, 6, 9), null, "punctuation and whitespace do not invent word times");
  assert.equal(selectedInterval(file, ranges, source.length - 1, source.length), null);
  assert.equal(selectedInterval(file, ranges, 1, 1), null);
});

test("selecting a lexical gap expands only that partially timed utterance", () => {
  const transcript = "И да, приду в два!";
  const timed = mapSegmentWords(transcript, [{
    id: 8, text: transcript, start_ms: 500, end_ms: 4100,
    words: [{ from_utf16: 2, to_utf16: 4, start_ms: 800, end_ms: 1130 }, { from_utf16: 14, to_utf16: 17, start_ms: 3550, end_ms: 3980 }],
  }], "file", true);
  const clip = (from, to) => selectedInterval({ transcript }, timed, from, to);
  assert.equal(clip(4, 6), null);
  assert.deepEqual(clip(2, 6), { startMs: 800, endMs: 1130 });
  assert.deepEqual(clip(0, 1), { startMs: 500, endMs: 4100 });
  assert.deepEqual(clip(7, 9), { startMs: 500, endMs: 4100 });
  assert.deepEqual(clip(2, 11), { startMs: 500, endMs: 4100 });
  assert.deepEqual(clip(14, 18), { startMs: 3550, endMs: 3980 });
});

test("draft changes maintain UTF-16 offsets and independently timed repeated words", () => {
  const prefix = "𝄞 ";
  const edits = [{ from: 0, to: prefix.length, delta: prefix.length }, { from: 3, to: 8, delta: 3 }];
  const draft = `${prefix}Точно${source.slice(2)}`;
  const edited = { ...file, edits, draft };
  const secondWord = draft.indexOf("да");
  const visible = editedTimings(ranges, edits);
  assert.deepEqual(visible.map((r) => draft.slice(r.from, r.to)), ["да", "Здесь целый фрагмент."]);
  assert.deepEqual(selectedInterval(edited, ranges, secondWord, secondWord + 2), { startMs: 800, endMs: 1250 });
  assert.equal(selectedInterval(edited, ranges, 0, prefix.length), null, "new prefix has no source time");
  assert.deepEqual(selectedInterval(edited, ranges, 3, 7), { startMs: 100, endMs: 500 });
  const deleted = { ...file, draft: source.slice(4), edits: [{ from: 0, to: 0, delta: -4 }] };
  assert.deepEqual(selectedInterval(deleted, ranges, 0, 3), { startMs: 800, endMs: 1250 });
});

test("undoing one replacement restores its original timestamp even with a separate earlier correction", async () => {
  const { doc, windowMock, resultContent } = createTranscriptFixture();
  const controller = setupTranscript({ document: doc, window: windowMock, invoke(command) {
    if (command === "get_transcript_page") return { segments, duration_ms: 3200, available: true };
  } });
  await controller.openResult({ files: [{ file_id: "one", input_path: "/a.wav", transcript: source, outputs: [] }] });
  controller.toggleEdit();
  const editor = resultContent.querySelector("#result-editor");
  const change = (text, caret) => {
    editor.value = text;
    editor.selectionStart = editor.selectionEnd = caret;
    editor.dispatch("input");
  };
  change(`Вот: ${source}`, 5);
  change(`Вот: Да, точно${source.slice(6)}`, 14);
  change(`Вот: ${source}`, 11);
  controller.toggleEdit();
  const restored = resultContent.querySelectorAll(".transcript-word")[1];
  assert.equal(restored.textContent, "да");
  assert.equal(restored.getAttribute("data-start-ms"), "800");
});

test("leaving Result stops ordinary audio and rejects a late position update", async () => {
  const { doc, windowMock, resultContent, resultBar } = createTranscriptFixture();
  let play = null;
  let stopped = 0;
  const controller = setupTranscript({ document: doc, window: windowMock, invoke(command, args) {
    if (command === "get_transcript_page") return { segments, duration_ms: 3200, available: true };
    if (command === "play_at") play = args;
    if (command === "stop_playback") stopped++;
  } });
  await controller.openResult({ files: [{ file_id: "one", input_path: "/a.wav", transcript: source, outputs: [] }] });
  const fragment = resultContent.querySelector(".transcript-fragment");
  fragment.click();
  await new Promise(setImmediate);
  assert.deepEqual(play, { fileId: "one", positionMs: 1800 });
  assert.equal(fragment.getAttribute("data-active"), "true");
  controller.setPage("processing");
  assert.equal(stopped, 1);
  assert.equal(controller.handlePosition({ file_id: "one", position_ms: 2500, state: "playing" }), false);
  assert.equal(resultBar.bar.getAttribute("data-state"), "stopped");
  assert.equal(fragment.getAttribute("data-active"), "false");
});
