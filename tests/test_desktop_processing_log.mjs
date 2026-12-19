import test from "node:test";
import assert from "node:assert/strict";
import { logEntry, setupProcessingLog } from "../desktop/ui/processing-log.js";

test("copied stages retain progress but never raw messages, paths or opaque identifiers", () => {
  const payload = {
    stage: "verifying_model", job_id: "private-id", message: "Bearer token",
    input_path: "/tmp/private-file", percent: 42.8, bytes_done: 4280000, bytes_total: 10000000,
  };
  assert.equal(logEntry(payload, false, 2), "#2 · Проверка SHA-256 · 4.1 / 9.5 МиБ · 42%");
  assert.equal(logEntry({ stage: "downloading_model", bytes_done: 1048576, bytes_total: 0 }, true),
    "Downloading model · 1.0 MiB");
  assert.equal(logEntry({ ...payload, stage: payload.message }, true), null);
  assert.equal(logEntry({ ...payload, bytes_done: payload.message, percent: "42% token" }, true), "Verifying SHA-256");
});

test("rapid updates keep stage transitions, separate queued files and reset for a new job", () => {
  const pre = {
    childNodes: [], append(node) { this.childNodes.push(node); },
    get lastChild() { return this.childNodes.at(-1); },
    get textContent() { return this.childNodes.map(n => n.data).join(""); },
    replaceChildren() { this.childNodes = []; },
  };
  let click, copied;
  const button = { addEventListener(_, fn) { click = fn; } };
  const log = setupProcessingLog({
    documentElement: { lang: "en" }, createTextNode: data => ({ data }),
    querySelector: () => ({ querySelector: key => ({ pre, button, summary: {} })[key] }),
  }, text => { copied = text; });
  log.start();
  for (let percent = 0; percent <= 100; percent++) log.update({ stage: "downloading_model", percent });
  log.update({ stage: "transcribing", percent: 50 }, 1);
  log.update({ stage: "transcribing", percent: 50 }, 2);
  log.update({ stage: "cancelled", message: "sensitive error" });
  click();
  assert.deepEqual(copied.trim().split("\n").map(line => line.split("  ")[1]), [
    "Preparing", "Downloading model · 100%", "#1 · Transcribing · 50%", "#2 · Transcribing · 50%", "Cancelled",
  ]);
  log.start();
  click();
  assert.doesNotMatch(copied, /Transcribing|Cancelled/);
  log.finish();
});
