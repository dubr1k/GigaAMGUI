import test from "node:test";
import assert from "node:assert/strict";
import { createHistoryStore, setupHistory } from "../desktop/ui/history.js";

class MemoryStorage {
  values = new Map();
  getItem(key) { return this.values.has(key) ? this.values.get(key) : null; }
  setItem(key, value) { this.values.set(key, value); }
  removeItem(key) { this.values.delete(key); }
  contents() { return [...this.values.values()].join("\n"); }
}

function clockedStore(storage) {
  let elapsed = 0;
  return {
    history: createHistoryStore({ storage, now: () => 1735689600000, monotonicNow: () => elapsed }),
    advance(milliseconds) { elapsed += milliseconds; },
  };
}

function resultFor(...inputs) {
  return { files: inputs.map((input_path) => ({
    input_path,
    transcript: "confidential transcript",
    outputs: [{ format: "txt", path: "C:\\private-output\\secret.txt" }],
  })) };
}

test("completed jobs retain metadata, not paths or transcript, across restarts", () => {
  const storage = new MemoryStorage();
  const { history, advance } = clockedStore(storage);
  const local = "C:\\private-user\\voice.wav";
  const imported = "/private/tmp/import-12345/video.wav";
  const result = resultFor(local, imported);
  assert.equal(history.start("job-1", [local, imported], new Set([imported])), true);
  advance(1950);
  assert.equal(history.complete("job-1", result), true);

  const [entry] = history.entries();
  assert.deepEqual(entry.files, ["voice.wav", "Импортированная запись"]);
  assert.equal(entry.status, "completed");
  assert.equal(entry.durationMs, 1950);
  assert.equal(history.result("job-1"), result);
  for (const secret of [local, imported, "import-12345", "private-user", "private-output", "confidential transcript"]) {
    assert.equal(storage.contents().includes(secret), false);
  }

  const reopened = clockedStore(storage).history;
  assert.equal(reopened.entries()[0].status, "completed");
  assert.equal(reopened.result("job-1"), undefined);
});

test("podcast history confirms one transcript for the entire ordered queue only", () => {
  const storage = new MemoryStorage();
  const { history } = clockedStore(storage);
  const tracks = ["/local/mic.wav", "/secret/import.wav"];
  const merged = resultFor("Подкаст");
  merged.files[0].tracks = tracks;
  const start = (id) => history.start(id, tracks, new Set([tracks[1]]), { podcast: true, formats: ["txt"] });
  start("all");
  history.complete("all", merged);
  assert.equal(history.entries()[0].status, "completed");
  assert.equal(history.result("all"), merged);
  assert.doesNotMatch(storage.contents(), /secret|import.wav|private-output|confidential/);
  for (const [id, file] of Object.entries({
    partial: { tracks: tracks.slice(0, 1) },
    reordered: { tracks: [...tracks].reverse() },
    playable: { file_id: "track-0" },
    empty: { transcript: "  " },
    unsaved: { outputs: [] },
    wrongFormat: { outputs: [{ format: "srt", path: "/local/podcast.srt" }] },
  })) {
    start(id);
    history.complete(id, { files: [{ ...merged.files[0], ...file }] });
    assert.equal(history.entries()[0].status, "interrupted", id);
    assert.equal(history.result(id), undefined);
  }
  start("batch");
  history.complete("batch", resultFor(...tracks));
  assert.equal(history.entries()[0].status, "interrupted");
  history.start("regular", tracks);
  history.complete("regular", merged);
  assert.equal(history.entries()[0].status, "interrupted");
});

test("missing, mismatched or partial results are not reported as complete", () => {
  const history = clockedStore(new MemoryStorage()).history;
  const first = "/private/one.wav";
  const second = "/private/two.wav";
  history.start("missing", [first, second]);
  history.complete("missing", resultFor(first));
  history.start("different", [first]);
  history.complete("different", resultFor(second));
  history.start("unsaved", [first]);
  history.complete("unsaved", { files: [{ input_path: first, transcript: "text", outputs: [] }] });
  assert.deepEqual(history.entries().map((entry) => entry.status), ["interrupted", "interrupted", "interrupted"]);
  assert.equal(history.result("missing"), undefined);
});

test("cancellation is confirmed by the worker, not merely requested", () => {
  const storage = new MemoryStorage();
  const history = clockedStore(storage).history;
  history.start("cancelled", ["/local/first.wav"]);
  history.fail("cancelled", "Задание отменено\nУже сохранённые файлы (не удалены):\n/private/partial.txt", { cancelRequested: true });
  history.start("ambiguous", ["/local/second.wav"]);
  history.fail("ambiguous", "Ошибка при обработке /private/second.wav", { cancelRequested: true });
  history.start("failed", ["/local/third.wav"]);
  history.fail("failed", "Ошибка при обработке /private/third.wav");
  assert.equal(history.entries({ filter: "cancelled" })[0].id, "cancelled");
  assert.equal(history.entries({ filter: "interrupted" })[0].id, "ambiguous");
  assert.equal(history.entries({ filter: "failed" })[0].id, "failed");
  assert.equal(storage.contents().includes("/private/"), false);
});

test("a reopened running entry is interrupted rather than indefinitely processing", () => {
  const storage = new MemoryStorage();
  const { history } = clockedStore(storage);
  history.start("running", ["/private/meeting.wav"]);
  const reopened = clockedStore(storage).history;
  assert.equal(reopened.entries({ filter: "processing" }).length, 0);
  assert.equal(reopened.entries({ filter: "interrupted" })[0].durationMs, null);
  assert.equal(clockedStore(storage).history.entries()[0].status, "interrupted");
});

test("search and status filters combine without searching private paths", () => {
  const history = clockedStore(new MemoryStorage()).history;
  history.start("first", ["/confidential/Совещание.WAV"]);
  history.complete("first", resultFor("/confidential/Совещание.WAV"));
  history.start("second", ["/confidential/Разговор.wav"]);
  history.fail("second", "error");
  assert.deepEqual(history.entries({ filter: "completed", query: "СОВЕЩАНИЕ" }).map((entry) => entry.id), ["first"]);
  assert.equal(history.entries({ filter: "failed", query: "совещание" }).length, 0);
  assert.deepEqual(history.entries({ query: "ошибка" }).map((entry) => entry.id), ["second"]);
  assert.equal(history.entries({ query: "confidential" }).length, 0);
});

test("damaged saved history is not overwritten without an explicit clear", () => {
  const storage = new MemoryStorage();
  const key = "gigaam-desktop-processing-history-v1";
  storage.setItem(key, "not-json");
  const history = clockedStore(storage).history;
  assert.notEqual(history.storageProblem(), "");
  history.start("new", ["/private/voice.wav"]);
  history.fail("new", "error");
  assert.equal(storage.getItem(key), "not-json");
  assert.equal(history.clear(), true);
  assert.equal(storage.getItem(key), null);
  history.start("after-clear", ["/private/next.wav"]);
  assert.equal(JSON.parse(storage.getItem(key)).records[0].id, "after-clear");
});

test("clear is unavailable during a job and does not retain in-memory results", () => {
  const storage = new MemoryStorage();
  const history = clockedStore(storage).history;
  const path = "/private/voice.wav";
  history.start("running", [path]);
  assert.equal(history.clear(), false);
  assert.equal(history.entries().length, 1);
  history.complete("running", resultFor(path));
  assert.ok(history.result("running"));
  assert.equal(history.clear(), true);
  assert.deepEqual(history.entries(), []);
  assert.equal(history.result("running"), undefined);
  assert.equal(storage.contents(), "");
});

test("eviction on clear notifies playback cleanup with the stored file ids", () => {
  const evicted = [];
  const storage = new MemoryStorage();
  let elapsed = 0;
  const history = createHistoryStore({ storage, now: () => 1735689600000, monotonicNow: () => elapsed, onEvict: (results) => evicted.push(results) });
  const input = "/private/voice.wav";
  const result = {
    files: [{
      input_path: input, transcript: "text", outputs: [{ format: "txt", path: "/out/voice.txt" }], file_id: "job-file-0",
    }],
  };
  history.start("job", [input]);
  history.complete("job", result);
  assert.equal(history.result("job"), result);
  assert.equal(history.result("job").files[0].file_id, "job-file-0");
  assert.equal(evicted.length, 0);
  assert.equal(history.clear(), true);
  assert.equal(evicted.length, 1);
  assert.equal(evicted[0][0].files[0].file_id, "job-file-0");
});

test("storage failures leave the processing outcome available in the window", () => {
  const storage = {
    getItem() { return null; },
    setItem() { throw new Error("quota"); },
    removeItem() { throw new Error("denied"); },
  };
  const history = clockedStore(storage).history;
  const path = "/private/voice.wav";
  history.start("job", [path]);
  history.complete("job", resultFor(path));
  assert.equal(history.entries()[0].status, "completed");
  assert.ok(history.result("job"));
  assert.notEqual(history.storageProblem(), "");
  assert.equal(history.clear(), true);
  assert.notEqual(history.storageProblem(), "");
});

test("history view and notification errors cannot interrupt a processing result", () => {
  const storage = new MemoryStorage();
  const originalDocument = Object.getOwnPropertyDescriptor(globalThis, "document");
  const originalStorage = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "document", {
    configurable: true,
    value: { querySelector() { throw new Error("view unavailable"); } },
  });
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: storage });
  try {
    const history = setupHistory({ showToast() { throw new Error("notification unavailable"); } });
    const input = "/private/voice.wav";
    const result = resultFor(input);
    assert.equal(history.start("job", [input]), true);
    assert.equal(history.complete("job", result), true);
    assert.equal(clockedStore(storage).history.entries()[0].status, "completed");
  } finally {
    if (originalDocument) Object.defineProperty(globalThis, "document", originalDocument);
    else delete globalThis.document;
    if (originalStorage) Object.defineProperty(globalThis, "localStorage", originalStorage);
    else delete globalThis.localStorage;
  }
});
