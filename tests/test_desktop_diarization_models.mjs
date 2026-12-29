import test from "node:test";
import assert from "node:assert/strict";
import { setupDiarizationControls } from "../desktop/ui/diarization-models.js";

class Element {
  constructor(id) {
    this.id = id;
    this.listeners = new Map();
    this.attributes = new Map();
    this.hidden = false;
    this.disabled = false;
    this.checked = false;
    this.textContent = "";
  }
  addEventListener(type, listener) { this.listeners.set(type, listener); }
  setAttribute(name, value) { this.attributes.set(name, value); }
  fire(type) { return this.listeners.get(type)?.(); }
}

class Select extends Element {
  constructor() {
    super("asr-diarization-model");
    this.options = [{ value: "pyannote-community" }, { value: "wespeaker_resnet34" }];
    this.value = this.options[0].value;
    this.disabled = true;
  }
  replaceChildren(...options) { this.options = options; this.value = options[0]?.value ?? ""; }
  choose(value) { this.value = value; this.fire("change"); }
}

function view(invoke) {
  const toggle = new Element("asr-diarization");
  toggle.disabled = true;
  const select = new Select();
  const status = new Element("asr-diarization-status");
  const retry = new Element("retry-diarization-models");
  const wespeakerHelp = new Element("asr-diarization-wespeaker-help");
  const communityHelp = new Element("asr-diarization-community-help");
  const podcast = new Element("asr-podcast");
  const elements = [podcast, toggle, select, status, retry, wespeakerHelp, communityHelp];
  const document = { querySelector: (selector) => elements.find((element) => `#${element.id}` === selector) };
  const controls = setupDiarizationControls({ document, invoke });
  return { podcast, toggle, select, status, retry, wespeakerHelp, communityHelp, controls };
}

test("podcast rules out diarization even when a pending model check finishes", async () => {
  let finish;
  const ui = view(() => new Promise((resolve) => { finish = resolve; }));
  const loading = ui.controls.refresh();
  ui.toggle.checked = true;
  ui.podcast.checked = true;
  ui.podcast.fire("change");
  finish(["pyannote-community", "wespeaker_resnet34"]);
  await loading;
  assert.equal(ui.toggle.disabled, true);
  assert.equal(ui.toggle.checked, false);
  assert.equal(ui.select.disabled, true);
  assert.equal(ui.communityHelp.hidden, true);
  assert.equal(ui.wespeakerHelp.hidden, true);
  ui.podcast.checked = false;
  ui.podcast.fire("change");
  assert.equal(ui.toggle.disabled, false);
  ui.toggle.checked = true;
  ui.toggle.fire("change");
  assert.equal(ui.select.disabled, false);
});

test("available models can be selected independently and show the corresponding help", async () => {
  let finish;
  const ui = view(() => new Promise((resolve) => { finish = resolve; }));
  const loading = ui.controls.refresh();
  assert.equal(ui.toggle.disabled, true);
  assert.equal(ui.select.disabled, true);
  finish(["pyannote-community", "wespeaker_resnet34"]);
  await loading;
  assert.equal(ui.toggle.disabled, false);
  assert.equal(ui.select.value, "pyannote-community");
  assert.deepEqual(ui.select.options.map(({ value }) => value), ["pyannote-community", "wespeaker_resnet34"]);

  ui.toggle.checked = true;
  ui.toggle.fire("change");
  assert.equal(ui.select.disabled, false);
  ui.select.choose("wespeaker_resnet34");
  assert.equal(ui.wespeakerHelp.hidden, false);
  assert.equal(ui.communityHelp.hidden, true);
  assert.equal(ui.select.attributes.get("aria-describedby"), ui.wespeakerHelp.id);
  ui.select.choose("pyannote-community");
  assert.equal(ui.communityHelp.hidden, false);
  assert.equal(ui.wespeakerHelp.hidden, true);
  assert.equal(ui.select.attributes.get("aria-describedby"), ui.communityHelp.id);
  ui.toggle.checked = false;
  ui.toggle.fire("change");
  assert.equal(ui.select.disabled, true);
});

test("a platform with only WeSpeaker does not offer Community-1", async () => {
  const ui = view(async () => ["wespeaker_resnet34"]);
  await ui.controls.refresh();
  assert.equal(ui.select.value, "wespeaker_resnet34");
  assert.deepEqual(ui.select.options.map(({ value }) => value), ["wespeaker_resnet34"]);
  assert.equal(ui.wespeakerHelp.hidden, false);
  assert.equal(ui.communityHelp.hidden, true);
});

test("failed or empty capability checks leave diarization disabled and can be retried", async () => {
  let attempt = 0;
  const ui = view(async () => {
    attempt += 1;
    if (attempt === 1) throw new Error("служба недоступна");
    if (attempt === 2) return [];
    return ["pyannote-community", "wespeaker_resnet34"];
  });
  await ui.controls.refresh();
  assert.equal(ui.toggle.disabled, true);
  assert.equal(ui.select.disabled, true);
  assert.match(ui.status.textContent, /служба недоступна/);
  assert.equal(ui.retry.hidden, false);
  await ui.retry.fire("click");
  assert.equal(ui.toggle.disabled, true);
  assert.match(ui.status.textContent, /пустой список/);
  await ui.retry.fire("click");
  assert.equal(ui.toggle.disabled, false);
  assert.equal(ui.retry.hidden, true);
  assert.equal(ui.status.hidden, true);
  assert.deepEqual(ui.select.options.map(({ value }) => value), ["pyannote-community", "wespeaker_resnet34"]);
});

test("without the desktop runtime no diarization backend is advertised", async () => {
  const ui = view(null);
  await ui.controls.refresh();
  assert.equal(ui.toggle.disabled, true);
  assert.equal(ui.select.disabled, true);
  assert.match(ui.status.textContent, /только в настольном приложении/);
  assert.equal(ui.retry.hidden, true);
});
