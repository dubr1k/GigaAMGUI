import test from "node:test";
import assert from "node:assert/strict";
import { setupUpdates } from "../desktop/ui/updates.js";
import { setupReleaseNotes } from "../desktop/ui/release-notes/notes.js";
import { MockDocument } from "./desktop_dom_fixture.mjs";

function fixture(settings, status = {}, fail = "") {
  const dom = new MockDocument();
  const elements = { "#update-notes": dom.createElement("div") };
  const document = { documentElement: dom.documentElement, querySelector(key) {
    return elements[key] ??= { addEventListener(event, fn) { this[event] = fn; } };
  }};
  const calls = [];
  const notifications = [];
  const release = { current: "3.3.1", supported: true, ready: false, size: 1e6, ...status };
  const invoke = async (command, { action } = {}) => {
    calls.push(action || command);
    if (action === fail) throw new Error("недоступно");
    if (action === "check") release.version = "3.10.0";
    if (action === "download") release.ready = true;
    if (["schedule","unschedule"].includes(action)) release.scheduled = action === "schedule";
    return { ...release };
  };
  const copies = [];
  const updates = setupUpdates({ document, invoke, settings, saveSettings() {}, showToast: (m) => notifications.push(m),
    copyText: (url) => copies.push(url) });
  return { calls, elements, notifications, copies, updates };
}

test("manual checks are local until requested, then show the user a download", async () => {
  const { calls, elements, updates } = fixture({ updateMode: "manual" });
  await updates.start();
  assert.deepEqual(calls, ["status"]);
  await elements["#update-check"].click();
  assert.deepEqual(calls, ["status", "check"]);
  assert.match(elements["#update-status"].textContent, /3\.10\.0/);
  await elements["#update-action"].click();
  assert.match(elements["#update-action"].textContent, /Установить/);
  await elements["#update-action"].click();
  assert.deepEqual(calls, ["status", "check", "download", "install"]);
});

test("notes navigate within the panel and keep the reading position through download and skip", async () => {
  const notes = [
    "# Release", "", "[Русский](#%D1%80%D1%83%D1%81%D1%81%D0%BA%D0%B8%D0%B9) · [English](#english)", "",
    "## Русский", "", "3. **Сохраните** *файл*", "4. Откройте его", "", "- Дальше", "",
    "> Как пример", "", "```sh", "echo '<tag>'", "```", "",
    "| OS | Package |", "|---|---|", "| Linux | `app_linux_x64` |", "", "## English", "Save the file.",
  ].join("\n");
  const { elements, updates } = fixture({ updateMode: "manual" }, { notes });
  await updates.start();
  assert.equal(elements["#update-details"].hidden, true);
  await elements["#update-check"].click();
  assert.equal(elements["#update-details"].hidden, false);
  const panel = elements["#update-notes"];
  assert.equal(panel.querySelector("h1").textContent, "Release");
  assert.equal(panel.querySelector("ol").start, 3);
  assert.equal(panel.querySelector("ol li strong").textContent, "Сохраните");
  assert.equal(panel.querySelector("li em").textContent, "файл");
  assert.equal(panel.querySelector("ul li").textContent, "Дальше");
  assert.equal(panel.querySelector("blockquote p").textContent, "Как пример");
  assert.equal(panel.querySelector("pre code").textContent, "echo '<tag>'");
  assert.deepEqual(panel.querySelectorAll("thead th").map(node => node.textContent), ["OS", "Package"]);
  assert.equal(panel.querySelector("tbody td code").textContent, "app_linux_x64");
  const [ru, en] = panel.querySelectorAll("h2");
  const [toRu, toEn] = panel.querySelectorAll("button");
  ru.offsetTop = 90;
  en.offsetTop = 600;
  toRu.click();
  assert.equal(panel.ownerDocument.activeElement, ru);
  toEn.click();
  assert.equal(panel.ownerDocument.activeElement, en);
  assert.ok(panel.scrollTop > 500);
  const position = panel.scrollTop;
  await elements["#update-action"].click();
  await elements["#update-skip"].click();
  assert.equal(panel.scrollTop, position);
  assert.equal(panel.querySelector("h2"), ru);
  assert.equal(elements["#update-action"].hidden, true);
});

test("raw HTML, images and non-HTTPS links stay inert; desktop copies instead of navigating", async () => {
  const notes = [
    '<script>alert(1)</script>', '', '<img src="file:///tmp/bad" onerror="run()">', '',
    '![remote](https://example.org/track) ![local](file:///tmp/bad)', '',
    '[run](javascript:alert(1)) [data](data:text/html,bad) [file](file:///tmp/bad) [ipc](tauri://localhost)',
    '[relative](//example.org) [auth](https://u:p@example.org) [broken](https://[bad) [plain](http://example.org)',
    '[safe](https://example.org/changelog?q=1&lang=en)',
  ].join("\n");
  const { elements, updates, copies, calls } = fixture({ updateMode: "manual" }, { version: "3.5.0", notes });
  await updates.start();
  const desktop = elements["#update-notes"];
  const doc = desktop.ownerDocument;
  const web = doc.createElement("div");
  setupReleaseNotes(doc.createElement("details"), web, { browserLinks: true })(notes);
  for (const panel of [desktop, web]) {
    assert.equal(panel.querySelector("img,script,iframe,object"), null);
    assert.match(panel.textContent, /<script>alert\(1\)<\/script>/);
    assert.match(panel.textContent, /remote local/);
    assert.match(panel.textContent, /run data file ipc/);
  }
  assert.equal(desktop.querySelector("a"), null);
  assert.deepEqual(copies, []);
  assert.deepEqual(desktop.querySelectorAll("button").map(b => b.textContent), ["safe"]);
  desktop.querySelector("button").click();
  assert.deepEqual(copies, ["https://example.org/changelog?q=1&lang=en"]);
  assert.deepEqual(calls, ["status"]);
  assert.deepEqual(web.querySelectorAll("a").map(a => [a.href, a.target, a.rel]), [
    ["https://example.org/changelog?q=1&lang=en", "_blank", "noopener noreferrer"],
  ]);
});

test("old and empty release responses clear previous content without breaking plain notes", () => {
  const doc = new MockDocument();
  const details = doc.createElement("details");
  const panel = doc.createElement("div");
  const show = setupReleaseNotes(details, panel);
  for (const empty of [undefined, "", " \n\t", null]) {
    show("Plain release note\nSecond line");
    assert.equal(details.hidden, false);
    assert.equal(panel.textContent, "Plain release note\nSecond line");
    show(empty);
    assert.equal(details.hidden, true);
    assert.equal(panel.textContent, "");
  }
});

test("automatic installation is opt-in, daily, and waits for exit", async () => {
  const settings = { updateMode: "install" };
  const { calls, elements, updates } = fixture(settings);
  await updates.start();
  await updates.due();
  assert.deepEqual(calls, ["status", "check", "download", "schedule"]);
  elements["#update-mode"].value = "notify";
  await elements["#update-mode"].change();
  assert.equal(calls.at(-1), "unschedule");
  assert.equal(settings.updateMode, "notify");
});

test("skip prevents a scheduled installation until another version appears", async () => {
  const settings = { updateMode: "install", skippedUpdate: "3.10.0" };
  const { calls, notifications, updates } = fixture(settings);
  await updates.start();
  assert.deepEqual(calls, ["status","check"]);
  assert.equal(notifications.length, 0);
});

test("a failed check re-enables buttons and preserves the message", async () => {
  const { elements, updates } = fixture({ updateMode: "manual" }, {}, "check");
  await updates.start();
  await elements["#update-check"].click();
  assert.match(elements["#update-status"].textContent, /недоступно/);
  assert.equal(elements["#update-check"].disabled, false);
});

test("first run only notifies, and no existing opt-out is lost", async () => {
  for (const [settings, expected] of [[{}, ["status","check"]], [{ autoUpdates: false }, ["status"]]]) {
    const { calls, updates } = fixture(settings);
    await updates.start();
    assert.deepEqual(calls, expected);
  }
  const { calls, updates } = fixture({ updateMode: "install" }, { supported: false });
  await updates.start();
  assert.deepEqual(calls, ["status"]);
});
