import test from "node:test";
import assert from "node:assert/strict";
import { setupModelSelectors } from "../desktop/ui/model-cache.js";

class Select {
  constructor(value) { this.value = value; this.options = []; this.listeners = new Map(); }
  replaceChildren(...options) { this.options = options; this.value = options[0]?.value ?? ""; }
  addEventListener(type, listener) { this.listeners.set(type, listener); }
  choose(value) { this.value = value; this.listeners.get("change")?.(); }
}

function view(invoke) {
  const asr = new Select("v3");
  const live = new Select("ctc");
  const status = { textContent: "" };
  const elements = new Map([["#asr-model", asr], ["#live-model", live], ["#asr-model-cache-status", status]]);
  const document = { querySelector: (selector) => elements.get(selector), createElement: () => ({}) };
  const toasts = [];
  const models = setupModelSelectors({ document, invoke, showToast: (message) => toasts.push(message) });
  return { asr, live, status, toasts, models };
}

test("model selection distinguishes local files from files requiring a download", async () => {
  const items = [
    { id: "v3", label: "V3", installed: true },
    { id: "ctc", label: "CTC", installed: false },
  ];
  const ui = view(async () => items);
  await ui.models.refresh();
  assert.equal(ui.asr.value, "v3");
  assert.equal(ui.live.value, "ctc");
  assert.match(ui.status.textContent, /найдены на диске/i);
  assert.match(ui.status.textContent, /в память/i);
  ui.asr.choose("ctc");
  assert.match(ui.status.textContent, /скачивани/i);
  items[1].installed = true;
  await ui.models.refresh();
  assert.equal(ui.asr.value, "ctc");
  assert.equal(ui.live.value, "ctc");
  assert.match(ui.status.textContent, /найдены на диске/i);
});

test("a slower stale refresh cannot replace a newer cache state or the current selection", async () => {
  const pending = [];
  const ui = view(() => new Promise((resolve) => pending.push(resolve)));
  const earlier = ui.models.refresh();
  const later = ui.models.refresh();
  pending[1]([{ id: "v3", label: "V3", installed: true }, { id: "ctc", label: "CTC", installed: false }]);
  await later;
  ui.asr.choose("ctc");
  pending[0]([{ id: "v3", label: "V3", installed: false }]);
  await earlier;
  assert.equal(ui.asr.value, "ctc");
  assert.equal(ui.asr.options.length, 2);
  assert.match(ui.status.textContent, /скачивани/i);
});

test("a failed cache check reports an unknown state instead of claiming files are installed", async () => {
  let fail = false;
  const ui = view(async () => {
    if (fail) throw new Error("unavailable");
    return [{ id: "v3", label: "V3", installed: true }];
  });
  await ui.models.refresh();
  fail = true;
  await ui.models.refresh();
  assert.equal(ui.asr.value, "v3");
  assert.match(ui.status.textContent, /не удалось/i);
  assert.doesNotMatch(ui.status.textContent, /найдены на диске/i);
  assert.equal(ui.toasts.length, 1);
});
