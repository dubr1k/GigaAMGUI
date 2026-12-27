import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import {
  TRANSCRIPT_SCALE_STEPS,
  DEFAULT_TRANSCRIPT_SCALE,
  SETTINGS_STORAGE_KEY,
  normalizeTranscriptScale,
  stepTranscriptScale,
  resetTranscriptScale,
  createTranscriptScaleStore,
  renderTranscriptParagraphs,
  appendTranscriptText,
  captureScrollAnchor,
  restoreScrollAnchor,
  matchScaleShortcut,
  setupReading,
} from "../desktop/ui/reading.js";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const INDEX_HTML = fs.readFileSync(path.join(ROOT, "desktop/ui/index.html"), "utf8");
const STYLES_CSS = fs.readFileSync(path.join(ROOT, "desktop/ui/styles.css"), "utf8");

class MemoryStorage {
  values = new Map();
  getItem(key) { return this.values.has(key) ? this.values.get(key) : null; }
  setItem(key, value) { this.values.set(key, value); }
  removeItem(key) { this.values.delete(key); }
  contents() { return [...this.values.values()].join("\n"); }
}

class ClassList {
  constructor(owner) {
    this.owner = owner;
    this.set = new Set();
  }
  syncFromString(value) {
    this.set = new Set(String(value || "").split(/\s+/).filter(Boolean));
  }
  add(...names) { names.forEach((n) => this.set.add(n)); this.owner._className = [...this.set].join(" "); }
  remove(...names) { names.forEach((n) => this.set.delete(n)); this.owner._className = [...this.set].join(" "); }
  contains(name) { return this.set.has(name); }
  toggle(name, force) {
    const active = force === undefined ? !this.set.has(name) : Boolean(force);
    if (active) this.set.add(name);
    else this.set.delete(name);
    this.owner._className = [...this.set].join(" ");
    return active;
  }
}

class MockTextNode {
  constructor(data) {
    this.nodeType = 3;
    this.textContent = String(data);
    this.parentElement = null;
  }
}

class MockElement {
  constructor(doc, tagName = "div", id = "") {
    this.ownerDocument = doc;
    this.tagName = tagName.toUpperCase();
    this.nodeType = 1;
    this.id = id;
    this._className = "";
    this.classList = new ClassList(this);
    this.attributes = new Map();
    this.dataset = {};
    this.listeners = new Map();
    this.children = [];
    this.childNodes = [];
    this.hidden = false;
    this.disabled = false;
    this.value = "";
    this._text = "";
    this.parentElement = null;
    this.scrollTop = 0;
    this.scrollHeight = 0;
    this.clientHeight = 0;
    this.mutations = 0;
    this.style = {
      props: new Map(),
      setProperty(name, value) { this.props.set(name, String(value)); },
      getPropertyValue(name) { return this.props.get(name) || ""; },
    };
  }

  get className() { return this._className; }
  set className(value) { this._className = String(value || ""); this.classList.syncFromString(this._className); }

  get lastChild() { return this.childNodes.at(-1) ?? null; }

  get textContent() {
    if (this.childNodes.length) {
      return this.childNodes.map((child) => child.textContent).join("");
    }
    return this._text;
  }

  set textContent(value) {
    this.mutations += 1;
    this._text = String(value);
    this.childNodes = [];
    this.children = [];
  }

  append(...nodes) {
    this.mutations += 1;
    for (const node of nodes) {
      const wrapped = typeof node === "string" ? new MockTextNode(node) : node;
      wrapped.parentElement = this;
      this.childNodes.push(wrapped);
      if (wrapped.nodeType === 1) this.children.push(wrapped);
    }
  }

  replaceChildren(...nodes) {
    this.mutations += 1;
    this._text = "";
    this.childNodes = [];
    this.children = [];
    this.append(...nodes);
  }

  setAttribute(name, value) {
    const str = String(value);
    this.attributes.set(name, str);
    if (name.startsWith("data-")) {
      const key = name.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
      this.dataset[key] = str;
    }
  }

  getAttribute(name) { return this.attributes.get(name) ?? null; }
  removeAttribute(name) { this.attributes.delete(name); }

  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }

  removeEventListener(type, fn) {
    const list = this.listeners.get(type);
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }

  dispatch(type, event = {}) {
    const payload = { target: this, preventDefault() { this.defaultPrevented = true; }, stopPropagation() {}, ...event };
    for (const fn of this.listeners.get(type) ?? []) fn(payload);
    return payload;
  }

  click() { return this.disabled ? null : this.dispatch("click"); }
  focus() { this.ownerDocument.activeElement = this; }

  contains(target) {
    let cursor = target;
    while (cursor) {
      if (cursor === this) return true;
      cursor = cursor.parentElement;
    }
    return false;
  }

  matchesSimple(selector) {
    if (selector.startsWith("#")) return this.id === selector.slice(1);
    if (selector.startsWith(".")) return this.classList.contains(selector.slice(1));
    const attrEq = selector.match(/^\[([^=\]]+)="([^"]*)"\]$/);
    if (attrEq) return this.getAttribute(attrEq[1]) === attrEq[2];
    const attrPresent = selector.match(/^\[([^=\]]+)\]$/);
    if (attrPresent) return this.attributes.has(attrPresent[1]);
    return this.tagName === selector.toUpperCase();
  }

  querySelectorAll(selector) {
    const parts = selector.trim().split(/\s+/);
    const matches = [];
    const walk = (node) => {
      for (const child of node.children) {
        if (parts.length === 1) {
          if (child.matchesSimple(parts[0])) matches.push(child);
        } else if (child.matchesSimple(parts[parts.length - 1])) {
          let ancestor = child.parentElement;
          let idx = parts.length - 2;
          while (ancestor && idx >= 0) {
            if (ancestor.matchesSimple(parts[idx])) idx -= 1;
            ancestor = ancestor.parentElement;
          }
          if (idx < 0) matches.push(child);
        }
        walk(child);
      }
    };
    walk(this);
    return matches;
  }

  querySelector(selector) {
    return this.querySelectorAll(selector)[0] ?? null;
  }
}

class MockDocument {
  constructor() {
    this.documentElement = new MockElement(this, "html");
    this.documentElement.lang = "ru";
    this.body = new MockElement(this, "body");
    this.documentElement.append(this.body);
    this.activeElement = null;
    this.listeners = new Map();
  }
  createElement(tag) { return new MockElement(this, tag); }
  createTextNode(text) { return new MockTextNode(text); }
  querySelector(selector) { return this.documentElement.querySelector(selector); }
  querySelectorAll(selector) { return this.documentElement.querySelectorAll(selector); }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  removeEventListener(type, fn) {
    const list = this.listeners.get(type);
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }
  dispatch(type, event = {}) {
    const payload = { target: this.body, defaultPrevented: false, preventDefault() { this.defaultPrevented = true; }, ...event };
    for (const fn of this.listeners.get(type) ?? []) fn(payload);
    return payload;
  }
}

function buildScaleControl(doc, surface) {
  const anchor = doc.createElement("div");
  anchor.className = "popover-anchor";

  const trigger = doc.createElement("button");
  trigger.id = `${surface}-text-scale-btn`;
  trigger.setAttribute("data-scale-trigger", surface);
  trigger.setAttribute("aria-expanded", "false");
  const glyph = doc.createElement("span");
  glyph.className = "scale-glyph";
  glyph.textContent = "Аа";
  const badge = doc.createElement("span");
  badge.setAttribute("data-scale-badge", "");
  badge.textContent = "100%";
  trigger.append(glyph, badge);

  const popover = doc.createElement("div");
  popover.id = `${surface}-text-scale-popover`;
  popover.setAttribute("data-scale-popover", surface);
  popover.hidden = true;

  const heading = doc.createElement("strong");
  heading.setAttribute("data-scale-heading", "");
  const current = doc.createElement("span");
  current.setAttribute("data-scale-current", "");
  popover.append(heading, current);

  const stepper = doc.createElement("div");
  stepper.className = "scale-stepper";
  for (const action of ["decrease", "reset", "increase"]) {
    const btn = doc.createElement("button");
    btn.setAttribute("data-scale-action", action);
    stepper.append(btn);
  }
  popover.append(stepper);

  const presets = doc.createElement("div");
  presets.className = "scale-presets";
  for (const step of TRANSCRIPT_SCALE_STEPS) {
    const opt = doc.createElement("button");
    opt.className = "scale-option";
    opt.setAttribute("data-scale-value", String(step));
    opt.textContent = `${step}%`;
    presets.append(opt);
  }
  popover.append(presets);

  anchor.append(trigger, popover);
  return { anchor, trigger, popover };
}

function createReadingFixture({ width = 1280, storage = new MemoryStorage(), activePage = "result", paragraphHeights = [100, 100, 100, 100, 100] } = {}) {
  const doc = new MockDocument();
  const shell = doc.createElement("div");
  shell.className = "app-shell";
  doc.body.append(shell);

  const sidebar = doc.createElement("aside");
  sidebar.id = "app-sidebar";
  sidebar.className = "sidebar";
  shell.append(sidebar);

  const sidebarToggle = doc.createElement("button");
  sidebarToggle.id = "sidebar-toggle";
  const langToggle = doc.createElement("button");
  langToggle.id = "language-toggle";
  langToggle.className = "language-pill";
  shell.append(sidebarToggle, langToggle);

  const resultPage = doc.createElement("section");
  resultPage.className = "page page-reading";
  resultPage.setAttribute("data-page", "result");
  resultPage.hidden = activePage !== "result";

  const resultTitle = doc.createElement("h1");
  resultTitle.id = "result-title";
  const resultSummary = doc.createElement("span");
  resultSummary.id = "result-summary-pill";
  resultSummary.hidden = true;
  const resultScale = buildScaleControl(doc, "result");
  const copyResult = doc.createElement("button");
  copyResult.id = "copy-result";
  const resultLlm = doc.createElement("button");
  resultLlm.id = "result-to-llm";
  const detailsBtn = doc.createElement("button");
  detailsBtn.id = "result-details-btn";
  const detailsPopover = doc.createElement("div");
  detailsPopover.id = "result-details-popover";
  detailsPopover.hidden = true;
  const detailsTitle = doc.createElement("strong");
  detailsTitle.setAttribute("data-i18n-result", "detailsTitle");
  const resultStatus = doc.createElement("p");
  resultStatus.id = "result-status";
  const detailsBody = doc.createElement("div");
  detailsBody.id = "result-details-body";
  detailsPopover.append(detailsTitle, resultStatus, detailsBody);

  const resultContent = doc.createElement("div");
  resultContent.id = "result-content";
  resultContent.className = "result-body transcript-scroll";
  const resultPre = doc.createElement("pre");
  resultPre.className = "transcript-text";
  renderTranscriptParagraphs(
    resultPre,
    paragraphHeights.map((_, i) => `Абзац ${i + 1}: пример текста транскрипции.`).join("\n\n"),
    doc,
  );
  resultContent.append(resultPre);
  const footer = doc.createElement("footer");
  footer.id = "result-meta-footer";
  for (const id of ["result-language-legend", "result-speaker-legend"]) {
    const legend = doc.createElement("p");
    legend.id = id;
    footer.append(legend);
  }

  resultPage.append(
    resultTitle, resultSummary, resultScale.anchor, copyResult, resultLlm,
    detailsBtn, detailsPopover, resultContent, footer,
  );

  const livePage = doc.createElement("section");
  livePage.className = "page page-reading";
  livePage.setAttribute("data-page", "live");
  livePage.hidden = activePage !== "live";

  const liveParamsToggle = doc.createElement("button");
  liveParamsToggle.id = "live-params-toggle";
  const liveParamsPanel = doc.createElement("div");
  liveParamsPanel.id = "live-params-panel";
  const liveRecBtn = doc.createElement("button");
  liveRecBtn.id = "live-recording-btn";
  const liveRecPopover = doc.createElement("div");
  liveRecPopover.id = "live-recording-popover";
  liveRecPopover.hidden = true;
  const liveScale = buildScaleControl(doc, "live");
  const liveHeading = doc.createElement("h2");
  liveHeading.id = "live-transcript-heading";
  const liveCopy = doc.createElement("button");
  liveCopy.id = "live-copy";
  const liveLlm = doc.createElement("button");
  liveLlm.id = "live-llm";
  const liveScroll = doc.createElement("div");
  liveScroll.id = "live-transcript-scroll";
  const liveText = doc.createElement("pre");
  liveText.id = "live-text";
  liveText.className = "transcript-text";
  renderTranscriptParagraphs(
    liveText,
    paragraphHeights.map((_, i) => `Live реплика ${i + 1}`).join("\n"),
    doc,
  );
  liveScroll.append(liveText);
  livePage.append(
    liveParamsToggle, liveParamsPanel, liveRecBtn, liveRecPopover,
    liveScale.anchor, liveHeading, liveCopy, liveLlm, liveScroll,
  );

  const settingsSelect = doc.createElement("select");
  settingsSelect.setAttribute("data-setting", "transcript_scale_percent");
  shell.append(resultPage, livePage, settingsSelect);

  const containerTop = 100;
  const attachScaledGeometry = (scroller, preEl) => {
    scroller.clientHeight = 250;
    const scaleFactor = () => Number(doc.documentElement.style.getPropertyValue("--transcript-scale") || "1") || 1;
    Object.defineProperty(scroller, "scrollHeight", {
      configurable: true,
      get() {
        const factor = scaleFactor();
        return paragraphHeights.reduce((sum, h) => sum + h * factor, 0);
      },
    });
    scroller.getBoundingClientRect = () => ({ top: containerTop, bottom: containerTop + scroller.clientHeight, height: scroller.clientHeight });
    const spans = preEl.querySelectorAll(".transcript-paragraph");
    spans.forEach((span, idx) => {
      span.getBoundingClientRect = () => {
        const factor = scaleFactor();
        const before = paragraphHeights.slice(0, idx).reduce((sum, h) => sum + h * factor, 0);
        const height = paragraphHeights[idx] * factor;
        const top = containerTop + before - scroller.scrollTop;
        return { top, bottom: top + height, height };
      };
    });
    return spans;
  };

  const resultSpans = attachScaledGeometry(resultContent, resultPre);
  const liveSpans = attachScaledGeometry(liveScroll, liveText);

  let mediaListener = null;
  let currentWidth = width;
  const win = {
    get innerWidth() { return currentWidth; },
    matchMedia() {
      return {
        get matches() { return currentWidth <= 960; },
        addEventListener(_type, fn) { mediaListener = fn; },
        removeEventListener() { mediaListener = null; },
      };
    },
    resizeTo(nextWidth) {
      currentWidth = nextWidth;
      mediaListener?.();
    },
  };

  const reading = setupReading({ document: doc, window: win, storage });

  return {
    doc, win, storage, reading, shell,
    resultPage, livePage, resultContent, resultPre, resultSpans,
    liveScroll, liveText, liveSpans,
    resultScale, liveScale, detailsBtn, detailsPopover, detailsBody, resultStatus, resultTitle, resultSummary,
    sidebarToggle, liveParamsToggle, liveParamsPanel, langToggle, settingsSelect,
  };
}

test("scaleAfterRestart(125) == 125, resetScale() == 100, and discrete steps clamp cleanly", () => {
  const storage = new MemoryStorage();
  storage.setItem(SETTINGS_STORAGE_KEY, JSON.stringify({ theme: "dark", hfToken: "hf_secret_token" }));

  function scaleAfterRestart(targetScale) {
    const session1 = createTranscriptScaleStore({ storage });
    session1.setScale(targetScale);
    const session2 = createTranscriptScaleStore({ storage });
    return session2.getScale();
  }

  function resetScale() {
    const session = createTranscriptScaleStore({ storage });
    session.reset();
    const restarted = createTranscriptScaleStore({ storage });
    return restarted.getScale();
  }

  assert.equal(scaleAfterRestart(125), 125);
  assert.equal(resetScale(), 100);
  assert.equal(resetTranscriptScale(), 100);

  // Verify unrelated non-secret settings survive and secrets/transcripts are never persisted.
  const persisted = JSON.parse(storage.getItem(SETTINGS_STORAGE_KEY));
  assert.equal(persisted.theme, "dark");
  assert.equal(persisted.transcript_scale_percent, 100);
  assert.equal(Object.hasOwn(persisted, "hfToken"), false);
  assert.equal(storage.contents().includes("hf_secret_token"), false);

  // Verify allowed discrete steps, stepping, and clamping.
  assert.deepEqual([...TRANSCRIPT_SCALE_STEPS], [85, 100, 115, 125, 150, 175, 200]);
  assert.equal(normalizeTranscriptScale(undefined), DEFAULT_TRANSCRIPT_SCALE);
  assert.equal(normalizeTranscriptScale("not-a-number"), 100);
  assert.equal(normalizeTranscriptScale(40), 85);
  assert.equal(normalizeTranscriptScale(350), 200);
  assert.equal(normalizeTranscriptScale(124), 125);

  let current = 85;
  assert.equal(stepTranscriptScale(current, -1), 85);
  const climbed = [current];
  for (let i = 0; i < 10; i += 1) {
    current = stepTranscriptScale(current, 1);
    if (climbed.at(-1) !== current) climbed.push(current);
  }
  assert.deepEqual(climbed, [85, 100, 115, 125, 150, 175, 200]);
  assert.equal(stepTranscriptScale(200, 1), 200);
});

test("changing scale updates only CSS variable without redrawing transcript DOM and preserves visible paragraph anchor", () => {
  const fx = createReadingFixture({
    activePage: "result",
    paragraphHeights: [100, 100, 100, 100, 100, 100, 100, 100],
  });

  // Scroll to start of paragraph 3 (index 2, doc top 200) with 20px offset below container top.
  fx.resultContent.scrollTop = 180;
  const initialPre = fx.resultPre;
  const initialSpans = [...fx.resultSpans];
  const initialContentMutations = fx.resultContent.mutations;
  const initialPreMutations = fx.resultPre.mutations;

  assert.equal(captureScrollAnchor(fx.resultContent, fx.resultSpans).index, 1);

  // Position squarely on paragraph 3 (index 2): p2 top = 100 + 200 - 200 = 100 (offsetTop = 0).
  fx.resultContent.scrollTop = 200;
  assert.equal(captureScrollAnchor(fx.resultContent, fx.resultSpans).index, 2);

  // Scale 100% -> 150%
  assert.equal(fx.reading.setScale(150), 150);
  assert.equal(fx.doc.documentElement.style.getPropertyValue("--transcript-scale"), "1.5");
  assert.equal(fx.doc.documentElement.dataset.transcriptScale, "150");
  // No redraw of transcript container or paragraph nodes.
  assert.equal(fx.resultContent.children[0], initialPre);
  assert.deepEqual(fx.resultPre.querySelectorAll(".transcript-paragraph"), initialSpans);
  assert.equal(fx.resultContent.mutations, initialContentMutations);
  assert.equal(fx.resultPre.mutations, initialPreMutations);
  // Paragraph 3 (index 2) is now at doc top 300; scrollTop must adjust from 200 -> 300.
  assert.equal(fx.resultContent.scrollTop, 300);
  assert.equal(captureScrollAnchor(fx.resultContent, fx.resultSpans).index, 2);

  // Scroll 40% inside paragraph 3 (doc top 300, height 150 -> scrollTop = 360) and scale 150% -> 200%.
  fx.resultContent.scrollTop = 360;
  assert.equal(fx.reading.setScale(200), 200);
  // At 200%, paragraph 3 starts at 400 and has height 200; 40% into it is 480.
  assert.equal(fx.resultContent.scrollTop, 480);
  assert.equal(captureScrollAnchor(fx.resultContent, fx.resultSpans).index, 2);

  // Scale back down 200% -> 85% without DOM mutations.
  assert.equal(fx.reading.setScale(85), 85);
  assert.equal(fx.doc.documentElement.style.getPropertyValue("--transcript-scale"), "0.85");
  assert.equal(Math.round(fx.resultContent.scrollTop), Math.round(2 * 85 + 0.4 * 85));
  assert.equal(captureScrollAnchor(fx.resultContent, fx.resultSpans).index, 2);
  assert.equal(fx.resultContent.mutations, initialContentMutations);
  assert.equal(fx.resultPre.mutations, initialPreMutations);

  // Near the bottom of a short transcript, shrinking clamps cleanly to maxScroll without overscroll.
  fx.reading.setScale(200);
  fx.resultContent.scrollTop = fx.resultContent.scrollHeight - fx.resultContent.clientHeight;
  fx.reading.setScale(85);
  assert.ok(fx.resultContent.scrollTop <= fx.resultContent.scrollHeight - fx.resultContent.clientHeight);
  assert.ok(fx.resultContent.scrollTop >= 0);
});

test("scroll anchor preservation also works on Live view and preserves exact text on append", () => {
  const fx = createReadingFixture({
    activePage: "live",
    paragraphHeights: [120, 120, 120, 120],
  });

  // Top visible paragraph on Live is index 2 (doc top 240).
  fx.liveScroll.scrollTop = 240;
  const preMutationsBefore = fx.liveText.mutations;
  fx.reading.setScale(125);
  assert.equal(fx.doc.documentElement.style.getPropertyValue("--transcript-scale"), "1.25");
  assert.equal(fx.liveScroll.scrollTop, 300);
  assert.equal(fx.liveText.mutations, preMutationsBefore);

  // Streaming append preserves exact textContent and paragraph spans.
  const pre = fx.doc.createElement("pre");
  renderTranscriptParagraphs(pre, "Первая фраза", fx.doc);
  appendTranscriptText(pre, " продолжение\nВторая фраза\n\nТретья", fx.doc);
  assert.equal(pre.textContent, "Первая фраза продолжение\nВторая фраза\n\nТретья");
  assert.equal(pre.querySelectorAll(".transcript-paragraph").length, 3);
});

test("keyboard shortcuts (+, =, -, 0) work with Ctrl/Cmd on Result and Live views", () => {
  const fx = createReadingFixture({ activePage: "result" });

  assert.equal(matchScaleShortcut({ ctrlKey: true, key: "+" }), "increase");
  assert.equal(matchScaleShortcut({ metaKey: true, key: "=" }), "increase");
  assert.equal(matchScaleShortcut({ ctrlKey: true, key: "-" }), "decrease");
  assert.equal(matchScaleShortcut({ metaKey: true, key: "0" }), "reset");
  assert.equal(matchScaleShortcut({ ctrlKey: true, altKey: true, key: "+" }), null);

  const e1 = fx.doc.dispatch("keydown", { ctrlKey: true, key: "+" });
  assert.equal(e1.defaultPrevented, true);
  assert.equal(fx.reading.getScale(), 115);

  const e2 = fx.doc.dispatch("keydown", { metaKey: true, key: "=" });
  assert.equal(e2.defaultPrevented, true);
  assert.equal(fx.reading.getScale(), 125);

  const e3 = fx.doc.dispatch("keydown", { ctrlKey: true, key: "-" });
  assert.equal(e3.defaultPrevented, true);
  assert.equal(fx.reading.getScale(), 115);

  const e4 = fx.doc.dispatch("keydown", { metaKey: true, key: "0" });
  assert.equal(e4.defaultPrevented, true);
  assert.equal(fx.reading.getScale(), 100);

  // Switch to Live page and verify numpad shortcuts work there too.
  fx.resultPage.hidden = true;
  fx.livePage.hidden = false;
  const e5 = fx.doc.dispatch("keydown", { ctrlKey: true, code: "NumpadAdd", key: "+" });
  assert.equal(e5.defaultPrevented, true);
  assert.equal(fx.reading.getScale(), 115);

  // When neither Result nor Live is active, shortcut does not hijack.
  fx.livePage.hidden = true;
  const e6 = fx.doc.dispatch("keydown", { ctrlKey: true, key: "+" });
  assert.equal(e6.defaultPrevented, false);
  assert.equal(fx.reading.getScale(), 115);
});

test("Аа/Aa popovers, details popover, Escape focus restore, sync, and RU/EN localization work", () => {
  const fx = createReadingFixture({ activePage: "result" });

  // Open Result Аа popover and pick 175%.
  fx.resultScale.trigger.click();
  assert.equal(fx.resultScale.popover.hidden, false);
  assert.equal(fx.resultScale.trigger.getAttribute("aria-expanded"), "true");

  const option175 = fx.resultScale.popover.querySelector('[data-scale-value="175"]');
  option175.click();
  assert.equal(fx.reading.getScale(), 175);
  assert.equal(fx.liveScale.trigger.querySelector("[data-scale-badge]").textContent, "175%");
  assert.equal(fx.liveScale.popover.querySelector('[data-scale-value="175"]').getAttribute("aria-pressed"), "true");
  assert.equal(fx.settingsSelect.value, "175");

  // Opening Details closes the scale popover cleanly.
  fx.detailsBtn.click();
  assert.equal(fx.resultScale.popover.hidden, true);
  assert.equal(fx.detailsPopover.hidden, false);
  assert.equal(fx.detailsBtn.getAttribute("aria-expanded"), "true");

  // Pressing Escape closes Details and restores focus to its trigger.
  const esc = fx.doc.dispatch("keydown", { key: "Escape" });
  assert.equal(esc.defaultPrevented, true);
  assert.equal(fx.detailsPopover.hidden, true);
  assert.equal(fx.doc.activeElement, fx.detailsBtn);

  // Clicking outside closes any open popover cleanly.
  fx.liveScale.trigger.click();
  assert.equal(fx.liveScale.popover.hidden, false);
  fx.doc.dispatch("click", { target: fx.doc.body });
  assert.equal(fx.liveScale.popover.hidden, true);
  assert.equal(fx.liveScale.trigger.getAttribute("aria-expanded"), "false");

  // Populate Result details popover with file metadata without leaking anything to localStorage.
  fx.reading.updateResultDetails({
    files: [{
      input_path: "/private-user/meeting.wav",
      transcript: "Секретный текст транскрипции",
      outputs: [{ format: "txt", path: "/private-out/meeting.gigaam.txt" }, { format: "srt", path: "/private-out/meeting.gigaam.srt" }],
      language_segments: [{ language: "ru" }],
      segments: [{ speaker_status: "known" }],
    }],
  });
  assert.equal(fx.resultTitle.textContent, "meeting.wav");
  assert.match(fx.resultSummary.textContent, /TXT/);
  assert.match(fx.detailsBody.textContent, /meeting\.wav/);
  assert.match(fx.detailsBody.textContent, /RU/);
  const footer = fx.doc.querySelector("#result-meta-footer");
  assert.match(footer.textContent, /TinyASR: RU/);
  assert.match(footer.textContent, /Номера говорящих/);
  for (const secret of ["private-user", "private-out", "Секретный текст", "meeting.wav"]) {
    assert.equal(fx.storage.contents().includes(secret), false);
  }

  // Switch RU -> EN via language toggle and verify Аа -> Aa & accessible labels.
  assert.equal(fx.resultScale.trigger.querySelector(".scale-glyph").textContent, "Аа");
  fx.langToggle.click();
  assert.equal(fx.reading.getLanguage(), "en");
  assert.equal(fx.doc.documentElement.lang, "en");
  assert.match(footer.textContent, /Languages detected by TinyASR: RU/);
  assert.match(footer.textContent, /Speaker numbers/);
  assert.doesNotMatch(footer.textContent, /[А-Яа-я]/);
  assert.equal(fx.resultScale.trigger.querySelector(".scale-glyph").textContent, "Aa");
  assert.equal(fx.liveScale.trigger.querySelector(".scale-glyph").textContent, "Aa");
  assert.match(fx.resultScale.trigger.getAttribute("aria-label"), /Transcript text size \(175%\)/);
  assert.equal(fx.detailsBtn.textContent, "Details");
  assert.equal(fx.liveParamsToggle.textContent, "Parameters");
});

test("narrow viewports collapse sidebar and Live parameter panel cleanly while 1280px keeps them open", () => {
  const fx = createReadingFixture({ width: 1280, activePage: "live" });
  assert.equal(fx.reading.isSidebarCollapsed(), false);
  assert.equal(fx.shell.getAttribute("data-sidebar-collapsed"), "false");
  assert.equal(fx.reading.isLiveParamsCollapsed(), false);
  assert.equal(fx.liveParamsPanel.hidden, false);

  // Narrow viewport auto-collapses both panels.
  fx.win.resizeTo(760);
  assert.equal(fx.reading.isSidebarCollapsed(), true);
  assert.equal(fx.shell.getAttribute("data-sidebar-collapsed"), "true");
  assert.equal(fx.sidebarToggle.getAttribute("aria-expanded"), "false");
  assert.equal(fx.reading.isLiveParamsCollapsed(), true);
  assert.equal(fx.liveParamsPanel.hidden, true);
  assert.equal(fx.liveParamsToggle.getAttribute("aria-expanded"), "false");

  // User can explicitly open Live parameters in narrow viewport.
  fx.liveParamsToggle.click();
  assert.equal(fx.liveParamsPanel.hidden, false);
  assert.equal(fx.liveParamsToggle.getAttribute("aria-expanded"), "true");

  // Widening back to 1280 restores desktop defaults cleanly.
  fx.win.resizeTo(1280);
  assert.equal(fx.reading.isSidebarCollapsed(), false);
  assert.equal(fx.liveParamsPanel.hidden, false);
});

test("HTML and CSS enforce compact single-row Result header, isolated transcript scaling, and 200% narrow accessibility", () => {
  // Baseline before Task 1: Result page had a separate .page-heading (h1+p ~73px),
  // .card-title-row (h2+#result-status ~55px), legends above text, and a 25% .result-side-card.
  // Now inside [data-page="result"]: no .page-heading, no .result-side-card,
  // and a single compact .reading-bar row directly above #result-content.
  const resultSectionMatch = INDEX_HTML.match(/<section[^>]*data-page="result"[\s\S]*?<\/section>/);
  assert.ok(resultSectionMatch, "Result section must exist in index.html");
  const resultHtml = resultSectionMatch[0];
  assert.equal(resultHtml.includes('class="page-heading"'), false);
  assert.equal(resultHtml.includes("result-side-card"), false);
  assert.equal((resultHtml.match(/class="reading-bar"/g) || []).length, 1);

  const barIndex = resultHtml.indexOf('data-reading-bar="result"');
  const contentIndex = resultHtml.indexOf('id="result-content"');
  const languageLegendIndex = resultHtml.indexOf('id="result-language-legend"');
  const speakerLegendIndex = resultHtml.indexOf('id="result-speaker-legend"');
  assert.ok(barIndex > 0 && contentIndex > barIndex, "Single reading bar must precede #result-content");
  assert.ok(languageLegendIndex > contentIndex && speakerLegendIndex > contentIndex,
    "Legends must stay below #result-content so they do not push down the first transcript line");
  assert.match(resultHtml, /id="result-details-btn"[^>]*aria-controls="result-details-popover"/);
  assert.match(resultHtml, /id="result-details-popover"[^>]*hidden/);

  // Both Result and Live expose Аа trigger + all 7 discrete steps.
  for (const surface of ["result", "live"]) {
    assert.match(INDEX_HTML, new RegExp(`id="${surface}-text-scale-btn"[^>]*aria-label="[^"]+"`));
    assert.match(INDEX_HTML, new RegExp(`id="${surface}-text-scale-popover"[^>]*hidden`));
  }
  for (const step of TRANSCRIPT_SCALE_STEPS) {
    assert.equal((INDEX_HTML.match(new RegExp(`data-scale-value="${step}"`, "g")) || []).length, 2,
      `Step ${step}% must appear in both Result and Live popovers`);
  }

  // CSS scales ONLY transcript text relative to system font (rem) and preserves selection & wrapping at 200%.
  assert.match(STYLES_CSS, /--transcript-scale:\s*1;/);
  const scaleVarMatches = [...STYLES_CSS.matchAll(/var\(--transcript-scale/g)];
  assert.equal(scaleVarMatches.length, 2, "Only .transcript-text and .transcript-partial should use --transcript-scale");
  assert.match(STYLES_CSS, /\.transcript-text\s*\{[^}]*font-size:\s*calc\(1rem \* var\(--transcript-scale,\s*1\)\)[^}]*overflow-wrap:\s*anywhere[^}]*user-select:\s*text/s);
  assert.match(STYLES_CSS, /\.transcript-partial\s*\{[^}]*font-size:\s*calc\(1rem \* var\(--transcript-scale,\s*1\)\)[^}]*user-select:\s*text/s);
  assert.match(STYLES_CSS, /\.app-shell\[data-sidebar-collapsed="true"\]/);
  assert.match(STYLES_CSS, /@media\s*\(max-width:\s*960px\)/);
  assert.match(STYLES_CSS, /@media\s*\(max-width:\s*640px\)[\s\S]*\.reading-popover/);
});
