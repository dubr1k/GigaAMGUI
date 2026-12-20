// NODE_PATH=<isolated-prefix>/node_modules CHROMIUM=<path> node --test desktop/tests/*.test.cjs
// Only the test runner needs playwright-core; Tauri ships no browser dependency.
const test = require("node:test");
const assert = require("node:assert/strict");
const path = require("node:path");
const { chromium } = require("playwright-core");

test("find in new and journal results without touching timed words, playback or export", async (t) => {
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM });
  t.after(() => browser.close());
  const page = await browser.newPage({ viewport: { width: 1024, height: 720 } });
  page.setDefaultTimeout(4000);
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.route("**/*", (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== "http://localhost") return route.abort();
    return route.fulfill({ path: path.join(__dirname, "../ui", url.pathname) });
  });
  const text = "😀 Привет мир! [.*]\n" + "строка\n".repeat(100) + "ПРИВЕТ МИР";
  await page.addInitScript((transcript) => {
    window.calls = [];
    window.__TAURI__ = {
      event: { listen: async () => () => {} },
      core: { invoke: async (command, args) => {
        window.calls.push({ command, args });
        if (command === "plugin:dialog|open") return args.options.directory ? "/out" : ["/a.wav", "/b.wav"];
        if (command === "transcribe") return { files: args.request.inputs.map((input_path, i) => ({
          input_path, file_id: i ? null : "a", transcript: i ? "мир" : transcript,
          outputs: [{ format: "txt", path: `/out/Привет мир${i}.txt` }],
        })) };
        if (command === "get_transcript_page" && window.delayWords) {
          await new Promise((resolve) => { window.releaseWords = resolve; });
        }
        if (command === "get_transcript_page") return { available: true, duration_ms: 1000, segments: [{
          id: 0, text: "Привет мир", start_ms: 0, end_ms: 1000,
          words: [{ from_utf16: 0, to_utf16: 6, start_ms: 0, end_ms: 500 }],
        }] };
        return [];
      } },
    };
  }, text);
  await page.goto("http://localhost/index.html");
  await page.click("#choose-media");
  await page.click("#choose-output");
  await page.click("#start-processing");
  const pre = page.locator("#result-content pre");
  assert.equal(await pre.textContent(), text);
  const button = page.locator("#result-find");
  assert.ok(await button.isVisible(), "visible Find button");
  const input = page.locator("#result-find-input");
  const count = page.locator("#result-find-count");
  const current = () => page.evaluate(() => [...CSS.highlights.get("transcript-current")].map(String));
  await page.evaluate(() => {
    window.word = document.querySelector("#result-content .transcript-word");
    getSelection().setBaseAndExtent(word.firstChild, 4, word.firstChild, 1);
    window.calls.length = 0;
  });
  await button.click();
  await input.fill("вет ми");
  assert.equal(await count.textContent(), "1 / 2");
  assert.deepEqual(await current(), ["вет ми"]);
  assert.equal(await page.evaluate(() => CSS.highlights.get("transcript-matches").size), 2);
  await input.press("Shift+Enter");
  assert.deepEqual(await current(), ["ВЕТ МИ"]);
  assert.ok(await page.locator("#result-content").evaluate((el) => el.scrollTop > 0));
  await input.press("Enter");
  assert.equal(await count.textContent(), "1 / 2");
  await input.fill("[.*]");
  assert.deepEqual(await current(), ["[.*]"]);
  await input.fill("missing");
  assert.equal(await count.textContent(), "0 / 0");
  await input.press("Escape");
  assert.ok(await input.isHidden());
  assert.deepEqual(await page.evaluate(() => [word.isConnected, getSelection().toString(), CSS.highlights.size, calls.length]), [true, "рив", 0, 0]);
  assert.equal(await pre.textContent(), text);
  await page.keyboard.press("Control+f");
  await input.fill("МИР");
  await page.selectOption("#result-file-select", "1");
  assert.equal(await count.textContent(), "1 / 1");
  await page.click("#history");
  await page.click(".history-open");
  await page.click("#language-toggle");
  assert.equal(await button.textContent(), "Find");
  await page.keyboard.press("Meta+f");
  assert.ok(await input.evaluate((el) => el === document.activeElement));
  await input.fill("прИвеТ");
  await page.click("#result-find-next");
  assert.equal(await count.textContent(), "2 / 2");
  await page.click("#result-export-txt");
  assert.equal(await page.evaluate(() => calls.find((c) => c.command === "save_transcript_copy").args.text), text);
  await page.click("#result-edit-toggle");
  assert.ok(await input.isHidden());
  const editor = page.locator("#result-content textarea");
  await editor.fill("edited Draft");
  await page.click("#result-edit-toggle");
  await button.click();
  await input.fill("d dr");
  assert.deepEqual(await current(), ["d Dr"]);
  assert.equal(await pre.textContent(), "edited Draft");

  // Older webviews without CSS Custom Highlight must not rewrite word spans either.
  await page.addInitScript(() => {
    Object.defineProperty(CSS, "highlights", { value: undefined });
    window.delayWords = true;
  });
  await page.reload();
  await page.click("#choose-media");
  await page.click("#choose-output");
  await page.click("#start-processing");
  await button.click();
  await input.fill("МИР");
  const boxes = page.locator(".find-overlay > span");
  assert.equal(await boxes.count(), 2);
  await page.click("#result-find-prev");
  await page.evaluate(() => window.releaseWords());
  await page.waitForSelector("#result-content .transcript-word");
  assert.equal(await count.textContent(), "2 / 2");
  assert.ok(await boxes.last().evaluate((el) => el.classList.contains("current")));
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  assert.equal(await page.locator("#playback-follow").evaluate((el) => el.hidden), true);
  assert.equal(await pre.textContent(), text);
  await page.click("#result-find-close");
  assert.equal(await boxes.count(), 0);
  assert.deepEqual(errors, []);
});
