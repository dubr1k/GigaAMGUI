import test from "node:test";
import assert from "node:assert/strict";
import { setupModelLibrary } from "../desktop/ui/model-library.js";

function fixture({ listen, logs, onDownload } = {}) {
  const elements = {};
  const document = {
    querySelector(selector) {
      return elements[selector] ??= {
        addEventListener(event, callback) { this[event] = callback; },
        replaceChildren(...options) { this.options = options; this.value = options[0].value; }
      };
    },
    createElement() { return {}; }
  };
  const calls = [];
  let installed = false;
  let folder = "/legacy";
  let handler;
  let stopped = false;
  const wrappedListen = listen ? async (event, callback) => {
    await listen(event, callback);
    handler = callback;
    return () => { stopped = true; };
  } : undefined;
  const invoke = async (command, args) => {
    calls.push([command,args]);
    if (command === "model_storage") {
      if (args.choose) folder = "/new";
      return { directory: folder, community: false };
    }
    if (command === "download_model") {
      onDownload?.(handler);
      installed = true;
    }
  };
  const refresh = async () => [{ id: "asr", label: "ASR", installed }, {id:"test", label:"Test", installed:true}];
  const ui = setupModelLibrary({ document, invoke, refresh, showToast() {}, listen: wrappedListen, logs });
  return { elements, calls, ui, stopped: () => stopped };
}

test("changing folders does not download and leaves installed models alone", async () => {
  const { elements, calls, ui } = fixture();
  await ui.refresh();
  assert.equal(elements["#library-path"].textContent, "/legacy");
  await elements["#library-choose"].click();
  assert.equal(elements["#library-path"].textContent, "/new");
  assert.deepEqual(calls.map(([cmd])=>cmd), ["model_storage","model_storage"]);
  const select = elements["#library-select"];
  assert.equal(select.options.length,3);
  select.value = "test";
  select.change();
  assert.equal(elements["#library-download"].disabled,true);
});

test("downloads only the selected model and refreshes the actual installation status", async () => {
  const { elements, calls, ui } = fixture();
  await ui.refresh();
  await elements["#library-download"].click();
  assert.deepEqual(calls[1],["download_model",{model: "asr", directory: "/legacy"}]);
  assert.equal(elements["#library-download"].disabled,true);
  assert.match(elements["#library-status"].textContent,/на диске/);
  assert.equal(elements["#library-cancel"].hidden,true);
});

test("library events show binary MiB progress for this job only and reach the log", async () => {
  const seenEvents = [];
  const logs = {
    started: 0, updates: [], finished: false,
    start() { this.started += 1; },
    update(payload) { this.updates.push(payload); },
    finish() { this.finished = true; },
  };
  const { elements, ui, stopped } = fixture({
    logs,
    listen: async (event) => { seenEvents.push(event); },
    onDownload(handler) {
      handler({ payload: { job_id: "other", stage: "downloading_model", percent: 10 } });
      handler({ payload: { job_id: "model-library", stage: "downloading_model", bytes_done: 1_048_576, bytes_total: 4_194_304, percent: 25 } });
      assert.equal(elements["#library-status"].textContent, "Скачивание модели · 1.0 / 4.0 МиБ · 25%");
      assert.equal(elements["#library-progress"].value, 25);
      handler({ payload: { job_id: "model-library", stage: "verifying_model", bytes_done: 2_097_152, bytes_total: 4_194_304, percent: 50 } });
      assert.equal(elements["#library-status"].textContent, "Проверка SHA-256 · 2.0 / 4.0 МиБ · 50%");
      handler({ payload: { job_id: "model-library", stage: "completed", percent: 100 } });
      assert.equal(elements["#library-progress"].value, 100);
    }
  });
  await ui.refresh();
  await elements["#library-download"].click();
  assert.deepEqual(seenEvents, ["transcription-progress"]);
  assert.equal(stopped(), true);
  assert.equal(logs.started, 1);
  assert.deepEqual(logs.updates.map(({ stage }) => stage), ["downloading_model", "verifying_model", "completed"]);
  assert.equal(logs.finished, true);
});
