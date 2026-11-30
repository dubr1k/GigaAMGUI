import test from "node:test";
import assert from "node:assert/strict";
import { setupApiDocumentation } from "../desktop/ui/api-docs.js";

class Element {
  constructor(document, tagName) {
    this.ownerDocument = document;
    this.tagName = tagName.toUpperCase();
    this.children = [];
    this.attributes = new Map();
    this.listeners = new Map();
    this.text = "";
    this.disabled = false;
    this.hidden = false;
  }

  get textContent() { return this.text + this.children.map((child) => child.textContent).join(""); }
  set textContent(value) { this.text = String(value); this.children = []; }
  append(...children) {
    for (const child of children) {
      child.parentElement = this;
      this.children.push(child);
    }
  }
  replaceChildren(...children) { this.text = ""; this.children = []; this.append(...children); }
  after(...children) {
    const siblings = this.parentElement.children;
    const index = siblings.indexOf(this);
    for (const child of children) child.parentElement = this.parentElement;
    siblings.splice(index + 1, 0, ...children);
  }
  setAttribute(name, value) { this.attributes.set(name, String(value)); }
  getAttribute(name) { return this.attributes.get(name) ?? null; }
  removeAttribute(name) { this.attributes.delete(name); }
  addEventListener(type, listener) {
    if (!this.listeners.has(type)) this.listeners.set(type, []);
    this.listeners.get(type).push(listener);
  }
  dispatch(type, event = {}) {
    return Promise.all((this.listeners.get(type) ?? []).map((listener) => listener(event)));
  }
  click() { return this.disabled ? Promise.resolve() : this.dispatch("click", { target: this }); }
  focus() { this.ownerDocument.activeElement = this; }
  querySelector(selector) { return this.selectors?.get(selector) ?? null; }
  querySelectorAll(selector) { return selector === "button" ? this.children.filter((child) => child.tagName === "BUTTON") : []; }
}

class Document {
  createElement(tag) { return new Element(this, tag); }
  querySelector(selector) { return selector === '[data-page="api"]' ? this.page : null; }
  byId(id, node = this.page) {
    if (node.id === id) return node;
    for (const child of node.children) {
      const match = this.byId(id, child);
      if (match) return match;
    }
    return null;
  }
}

async function withView(invoke, run) {
  const previousDocument = Object.getOwnPropertyDescriptor(globalThis, "document");
  const previousWindow = Object.getOwnPropertyDescriptor(globalThis, "window");
  const document = new Document();
  const page = document.createElement("section");
  const grid = document.createElement("div");
  const examples = document.createElement("article");
  const docs = document.createElement("aside");
  const list = document.createElement("div");
  const openButton = document.createElement("button");
  const buttons = Array.from({ length: 6 }, () => document.createElement("button"));
  openButton.id = "open-api-docs";
  document.page = page;
  page.selectors = new Map([[".api-grid", grid], [".documentation-list", list], ["#open-api-docs", openButton]]);
  page.append(grid);
  grid.append(examples, docs);
  examples.append(openButton);
  docs.append(list);
  list.append(...buttons);
  const toasts = [];
  Object.defineProperty(globalThis, "document", { configurable: true, value: document });
  Object.defineProperty(globalThis, "window", {
    configurable: true,
    value: invoke ? { __TAURI__: { core: { invoke } } } : {},
  });
  try {
    setupApiDocumentation((message) => toasts.push(message));
    await run({ document, buttons, openButton, toasts });
  } finally {
    if (previousDocument) Object.defineProperty(globalThis, "document", previousDocument);
    else delete globalThis.document;
    if (previousWindow) Object.defineProperty(globalThis, "window", previousWindow);
    else delete globalThis.window;
  }
}

test("offline sections and the main button open distinct guidance and restore focus", async () => {
  await withView(null, async ({ document, buttons, openButton }) => {
    const panel = document.byId("api-documentation");
    const title = document.byId("api-documentation-title");
    assert.equal(panel.hidden, true);
    assert.match(document.byId("api-docs-note").textContent, /отдельно запущенного Python API/);
    const topics = [
      ["Быстрый старт", "python api.py"],
      ["Эндпоинты", "POST /v1/audio/transcriptions"],
      ["Параметры", "diarization_backend"],
      ["Примеры", "GIGAAM_API_KEY"],
      ["Форматы ответов", "verbose_json"],
    ];
    for (const [index, [expectedTitle, expectedContent]] of topics.entries()) {
      await buttons[index].click();
      assert.equal(panel.hidden, false);
      assert.equal(title.textContent, expectedTitle);
      assert.ok(panel.textContent.includes(expectedContent));
      assert.equal(document.activeElement, title);
      assert.equal(openButton.getAttribute("aria-expanded"), "true");
      for (const [otherIndex, button] of buttons.slice(0, 5).entries()) {
        assert.equal(button.getAttribute("aria-expanded"), String(otherIndex === index));
        assert.equal(button.getAttribute("aria-controls"), panel.id);
      }
    }
    await buttons[3].click();
    await panel.children[0].children[1].click();
    assert.equal(panel.hidden, true);
    assert.equal(document.activeElement, buttons[3]);
    assert.equal(buttons[3].getAttribute("aria-expanded"), "false");
    await openButton.click();
    assert.equal(title.textContent, "Быстрый старт");
    let prevented = false;
    await panel.dispatch("keydown", { key: "Escape", preventDefault() { prevented = true; } });
    assert.equal(prevented, true);
    assert.equal(panel.hidden, true);
    assert.equal(document.activeElement, openButton);
    assert.equal(openButton.getAttribute("aria-expanded"), "false");
  });
});

test("download calls only the native command, prevents repeats, and reports success", async () => {
  let resolveDownload;
  const calls = [];
  const invoke = (...args) => {
    calls.push(args);
    return new Promise((resolve) => { resolveDownload = resolve; });
  };
  await withView(invoke, async ({ document, buttons, toasts }) => {
    const download = buttons[5];
    download.focus();
    const pending = download.click();
    assert.equal(download.getAttribute("aria-disabled"), "true");
    assert.equal(document.activeElement, download);
    assert.equal(download.getAttribute("aria-busy"), "true");
    await download.dispatch("click");
    assert.deepEqual(calls, [["api_schema_download"]]);
    resolveDownload(true);
    await pending;
    assert.equal(download.getAttribute("aria-disabled"), null);
    assert.equal(download.getAttribute("aria-busy"), null);
    assert.equal(document.byId("api-docs-status").textContent, "OpenAPI сохранена.");
    assert.deepEqual(toasts, ["OpenAPI сохранена."]);
  });
});

test("cancelled saves are not reported as successes or errors", async () => {
  await withView(async () => false, async ({ document, buttons, toasts }) => {
    await buttons[5].click();
    assert.equal(document.byId("api-docs-status").textContent, "Сохранение OpenAPI отменено.");
    assert.equal(buttons[5].getAttribute("aria-disabled"), null);
    assert.deepEqual(toasts, []);
  });
});

test("existing-file error is actionable and the user can retry", async () => {
  const existing = "Файл уже существует. Выберите новое имя, чтобы не перезаписать его.";
  let calls = 0;
  await withView(async () => {
    if (++calls === 1) throw existing;
    return true;
  }, async ({ document, buttons, toasts }) => {
    await buttons[5].click();
    assert.equal(document.byId("api-docs-status").textContent, existing);
    assert.equal(buttons[5].getAttribute("aria-disabled"), null);
    await buttons[5].click();
    assert.equal(document.byId("api-docs-status").textContent, "OpenAPI сохранена.");
    assert.deepEqual(toasts, [existing, "OpenAPI сохранена."]);
    assert.equal(calls, 2);
  });
});

test("unexpected backend errors are not exposed and cannot leak tokens", async () => {
  const secret = "gam_secret_should_not_be_shown";
  await withView(async () => { throw new Error(`Authorization: Bearer ${secret}`); }, async ({ document, buttons, toasts }) => {
    await buttons[5].click();
    const status = document.byId("api-docs-status").textContent;
    assert.match(status, /Не удалось скачать OpenAPI/);
    assert.ok(!status.includes(secret));
    assert.ok(toasts.every((toast) => !toast.includes(secret)));
    assert.equal(buttons[5].getAttribute("aria-disabled"), null);
  });
});

test("non-desktop and invalid results never claim that OpenAPI was saved", async () => {
  await withView(null, async ({ document, buttons }) => {
    await buttons[5].click();
    assert.match(document.byId("api-docs-status").textContent, /только в настольном приложении/);
  });
  await withView(async () => undefined, async ({ document, buttons }) => {
    await buttons[5].click();
    assert.match(document.byId("api-docs-status").textContent, /Не удалось скачать OpenAPI/);
    assert.equal(buttons[5].getAttribute("aria-disabled"), null);
  });
});

test("known native failures show their safe, specific messages", async () => {
  const errors = [
    "Не удалось подготовить запрос к локальному API.",
    "Не удалось подключиться к локальному API по адресу 127.0.0.1:8000.",
    "Время ожидания локального API истекло.",
    "Доступ к схеме локального API запрещён.",
    "Локальный API не вернул схему OpenAPI.",
    "Локальный API перенаправил запрос. Перенаправления запрещены.",
    "Схема OpenAPI превышает 4 МиБ.",
    "Не удалось прочитать ответ локального API.",
    "Локальный API вернул некорректный JSON.",
    "Ответ локального API не является схемой OpenAPI.",
    "Не удалось открыть диалог сохранения.",
    "Не удалось использовать выбранный путь для сохранения.",
    "Не удалось сохранить файл. Проверьте права доступа и свободное место.",
    "Файл уже существует. Выберите новое имя, чтобы не перезаписать его.",
  ];
  for (const expected of errors) {
    await withView(async () => { throw new Error(expected); }, async ({ document, buttons, toasts }) => {
      await buttons[5].click();
      assert.equal(document.byId("api-docs-status").textContent, expected);
      assert.deepEqual(toasts, [expected]);
      assert.equal(buttons[5].getAttribute("aria-disabled"), null);
    });
  }
});
