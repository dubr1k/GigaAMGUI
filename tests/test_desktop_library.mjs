import test from "node:test";
import assert from "node:assert/strict";
import { setupModelLibrary } from "../desktop/ui/model-library.js";

function fixture() {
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
  const invoke = async (command, args) => {
    calls.push([command,args]);
    if (command === "model_storage") {
      if (args.choose) folder = "/new";
      return { directory: folder, community: false };
    }
    if (command === "download_model") installed = true;
  };
  const refresh = async () => [{ id: "asr", label: "ASR", installed }, {id:"test", label:"Test", installed:true}];
  const ui = setupModelLibrary({ document, invoke, refresh, showToast() {} });
  return { elements, calls, ui };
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
