// Minimal DOM fixture shared by the desktop transcript/playback Node tests.
export class MemoryStorage {
  values = new Map();
  getItem(key) { return this.values.has(key) ? this.values.get(key) : null; }
  setItem(key, value) { this.values.set(key, value); }
  removeItem(key) { this.values.delete(key); }
}

class ClassList {
  constructor(owner) { this.owner = owner; }
  _list() { return this.owner._className.split(/\s+/).filter(Boolean); }
  _save(list) { this.owner._className = [...new Set(list)].join(" "); }
  add(...names) { this._save([...this._list(), ...names]); }
  remove(...names) { this._save(this._list().filter((name) => !names.includes(name))); }
  contains(name) { return this._list().includes(name); }
  toggle(name, force) {
    const active = force === undefined ? !this.contains(name) : Boolean(force);
    if (active) this.add(name); else this.remove(name);
    return active;
  }
}

export class MockTextNode {
  constructor(data) {
    this.nodeType = 3;
    this.textContent = String(data);
    this.parentElement = null;
  }
}

export class MockElement {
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
    this.max = 0;
    this.min = 0;
    this.checked = false;
    this._text = "";
    this.parentElement = null;
    this.scrollTop = 0;
    this.scrollHeight = 0;
    this.clientHeight = 0;
    this.mutations = 0;
  }
  get className() { return this._className; }
  set className(value) { this._className = String(value || ""); }
  get lastChild() { return this.childNodes.at(-1) ?? null; }
  get textContent() {
    if (this.childNodes.length) return this.childNodes.map((child) => child.textContent).join("");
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
      if (!wrapped) continue;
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
  removeAttribute(name) {
    this.attributes.delete(name);
    if (name.startsWith("data-")) delete this.dataset[name.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase())];
  }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  removeEventListener(type, fn) {
    const list = this.listeners.get(type);
    if (!list) return;
    const index = list.indexOf(fn);
    if (index >= 0) list.splice(index, 1);
  }
  dispatch(type, event = {}) {
    const payload = {
      type, target: this, preventDefault() { this.defaultPrevented = true; }, stopPropagation() {},
      ...event,
    };
    if (payload.target === undefined) payload.target = this;
    for (const fn of [...(this.listeners.get(type) ?? [])]) fn(payload);
    if (type !== "scroll") {
      // Real events bubble; click/keydown handlers on containers rely on it.
      let ancestor = this.parentElement;
      while (ancestor && !payload._stopped) {
        ancestor._bubble(payload);
        ancestor = ancestor.parentElement;
      }
    }
    return payload;
  }
  _bubble(payload) {
    for (const fn of [...(this.listeners.get(payload.type) ?? [])]) fn(payload);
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
  closest(selector) {
    let cursor = this;
    while (cursor && cursor.nodeType === 1) {
      if (matchesSelector(cursor, selector)) return cursor;
      cursor = cursor.parentElement;
    }
    return null;
  }
  matches(selector) { return matchesSelector(this, selector); }
  querySelectorAll(selector) {
    const parts = selector.trim().split(/\s+/);
    const matches = [];
    const walk = (node) => {
      for (const child of node.children) {
        if (parts.length === 1) {
          if (matchesSelector(child, parts[0])) matches.push(child);
        } else if (matchesSelector(child, parts[parts.length - 1])) {
          let ancestor = child.parentElement;
          let idx = parts.length - 2;
          while (ancestor && idx >= 0) {
            if (matchesSelector(ancestor, parts[idx])) idx -= 1;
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
  querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }
}

function matchesSimple(element, selector) {
  let rest = selector;
  let ok = true;
  const tagMatch = rest.match(/^[a-zA-Z][a-zA-Z0-9-]*/);
  if (tagMatch) {
    ok = element.tagName === tagMatch[0].toUpperCase();
    rest = rest.slice(tagMatch[0].length);
  }
  const token = /(#[\w-]+)|(\.[\w-]+)|(\[[^\]=\s]+(?:="[^"]*")?\])/g;
  let match;
  let consumed = "";
  while ((match = token.exec(rest)) !== null) {
    consumed += match[0];
    if (match[1]) { if (element.id !== match[1].slice(1)) return false; }
    else if (match[2]) { if (!element.classList.contains(match[2].slice(1))) return false; }
    else {
      const attr = match[3].match(/^\[([^=\]]+)(?:="([^"]*)")?\]$/);
      if (!attr) return false;
      const value = element.getAttribute(attr[1]);
      if (attr[2] === undefined) { if (value === null) return false; }
      else if (value !== attr[2]) return false;
    }
  }
  if (consumed !== rest) {
    if (!rest.startsWith(":")) return false;
  }
  return ok;
}

export function matchesSelector(element, selector) {
  if (!element || element.nodeType !== 1) return false;
  return selector.split(",").some((part) => matchesSimple(element, part.trim()));
}

export class MockDocument {
  constructor({ lang = "ru" } = {}) {
    this.documentElement = new MockElement(this, "html");
    this.documentElement.lang = lang;
    this.body = new MockElement(this, "body");
    this.documentElement.append(this.body);
    this.activeElement = null;
    this.listeners = new Map();
    this.computedScale = "1";
  }
  createElement(tag) { return new MockElement(this, tag); }
  createTextNode(text) { return new MockTextNode(text); }
  querySelector(selector) { return this.body.querySelector(selector); }
  querySelectorAll(selector) { return this.body.querySelectorAll(selector); }
  addEventListener(type, fn) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(fn);
  }
  removeEventListener(type, fn) {
    const list = this.listeners.get(type);
    if (!list) return;
    const index = list.indexOf(fn);
    if (index >= 0) list.splice(index, 1);
  }
}

export function el(doc, tag, attrs = {}, parent = null, text = null) {
  const node = doc.createElement(tag);
  for (const [name, value] of Object.entries(attrs)) {
    if (name === "id") node.id = value;
    else if (name === "class") node.className = value;
    else if (name === "text") node.textContent = value;
    else if (name === "hidden") node.hidden = value;
    else if (name === "value") node.value = String(value);
    else node.setAttribute(name, value);
  }
  if (text !== null) node.textContent = text;
  if (parent) parent.append(node);
  return node;
}

export function playbackBar(doc, parent, { id = null, prefix = "" } = {}) {
  const bar = el(doc, "div", { class: "playback-bar", "data-state": "stopped", hidden: true, ...(id ? { id } : {}) }, parent);
  if (prefix) {
    bar.setAttribute(`data-${prefix}-bar`, prefix);
  }
  const toggle = el(doc, "button", { "data-playback-action": "toggle", ...(id ? { id: "playback-toggle" } : {}) }, bar);
  const stop = el(doc, "button", { "data-playback-action": "stop", ...(id ? { id: "playback-stop" } : {}) }, bar);
  const seek = el(doc, "input", { type: "range", "data-playback-seek": "", ...(id ? { id: "playback-seek" } : {}) }, bar);
  const position = el(doc, "span", { "data-playback-position": "", ...(id ? { id: "playback-position" } : {}) }, bar);
  const status = el(doc, "span", { "data-playback-status": "", ...(id ? { id: "playback-status" } : {}) }, bar);
  const mode = el(doc, "span", { "data-playback-mode": "", ...(id ? { id: "playback-mode" } : {}) }, bar);
  const follow = el(doc, "button", { "data-playback-action": "follow", ...(id ? { id: "playback-follow" } : {}), hidden: true }, bar);
  const rebind = el(doc, "button", { "data-playback-action": "rebind", ...(id ? { id: "playback-rebind" } : {}), hidden: true }, bar);
  return { bar, toggle, stop, seek, position, status, mode, follow, rebind };
}

export function createTranscriptFixture({ lang = "ru" } = {}) {
  const doc = new MockDocument({ lang });
  const resultPage = el(doc, "section", { class: "page", "data-page": "result" }, doc.body);
  const filesWrap = el(doc, "div", { id: "result-files", hidden: true }, resultPage);
  const fileSelect = el(doc, "select", { id: "result-file-select" }, filesWrap);
  el(doc, "button", { id: "result-edit-toggle" }, resultPage);
  el(doc, "button", { id: "result-export-txt" }, resultPage);
  const resultContent = el(doc, "div", { id: "result-content" }, resultPage);
  const resultBar = playbackBar(doc, resultPage, { id: "playback-bar", prefix: "result" });
  resultBar.bar.setAttribute("data-playback-bar", "result");

  const livePage = el(doc, "section", { class: "page", "data-page": "live" }, doc.body);
  const liveScroll = el(doc, "div", { id: "live-transcript-scroll" }, livePage);
  const liveText = el(doc, "pre", { id: "live-text" }, liveScroll);
  const liveBar = playbackBar(doc, livePage, { prefix: "live" });
  liveBar.bar.id = "live-playback-bar";
  const liveNote = el(doc, "p", { id: "live-playback-note", hidden: true }, livePage);

  const windowMock = {
    getSelection: () => null,
    setTimeout: (fn) => { fn(); return 0; },
  };
  return { doc, windowMock, resultPage, filesWrap, fileSelect, resultContent, resultBar, livePage, liveScroll, liveText, liveBar, liveNote };
}
