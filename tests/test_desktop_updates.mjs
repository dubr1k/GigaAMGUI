import test from "node:test";
import assert from "node:assert/strict";
import { setupUpdates } from "../desktop/ui/updates.js";

function fixture(settings, status = {}, fail = "") {
  const elements = {};
  const document = { querySelector(key) {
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
  const updates = setupUpdates({ document, invoke, settings, saveSettings() {}, showToast: (m) => notifications.push(m) });
  return { calls, elements, notifications, updates };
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
