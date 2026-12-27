// Started by the ignored rendered_result_video Rust test, which supplies a
// generated recording, real Result timings, a revocable stream and MP4 export.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";

if (process.env.GIGAAM_TEST_RESULT) await run();

async function run() {
  const { chromium } = createRequire(import.meta.url)(process.env.GIGAAM_TEST_PLAYWRIGHT);
  const root = fileURLToPath(new URL("../desktop/ui/", import.meta.url));
  const out = process.env.GIGAAM_TEST_SCREENSHOTS;
  const responses = createInterface({ input: process.stdin });
  const waiting = [];
  responses.on("line", (line) => waiting.shift()(JSON.parse(line)));
  const requests = [];
  function invoke(command, args) {
    requests.push(command);
    return new Promise((resolve) => {
      waiting.push(resolve);
      process.stdout.write(`${JSON.stringify({ command, args })}\n`);
    });
  }
  const executablePath = process.env.GIGAAM_TEST_CHROME;
  const browser = await chromium.launch({
    ...(executablePath ? { executablePath } : { channel: "chrome" }),
    headless: true, args: ["--mute-audio"],
  });
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, locale: "ru-RU" });
  page.setDefaultTimeout(4500);
  const errors = [];
  const received = [];
  page.on("pageerror", (error) => { errors.push(error.message); console.error(error.message); });
  page.on("console", (msg) => { if (msg.type() === "error") console.error(msg.text()); });
  page.on("response", (response) => {
    if (response.request().resourceType() === "media") received.push(response.status());
  });
  await page.exposeFunction("invokeResult", invoke);
  const types = { html: "text/html; charset=utf-8", js: "application/javascript", css: "text/css", ttf: "font/ttf", svg: "image/svg+xml" };
  const server = createServer(async (req, res) => {
    const path = req.url.slice(1).split("?")[0] || "index.html";
    if (path === "favicon.ico") return res.writeHead(204).end();
    if (!/^(?:(?:fonts|release-notes)\/)?[\w.-]+\.(?:html|css|js|ttf|svg)$/.test(path)) return res.writeHead(404).end();
    const file = await readFile(join(root, path)).catch(() => null);
    if (!file) return res.writeHead(404).end();
    res.setHeader("Content-Type", types[path.split(".").at(-1)]);
    if (path === "index.html") res.setHeader("Content-Security-Policy", process.env.GIGAAM_TEST_CSP);
    if (path === "app.js") {
      // Supply IPC at the existing injection boundary, then hand the app a
      // completed batch. Use its regular renderer, navigation and handlers.
      const script = file.toString().replace(/(transcript = setupTranscript\(\{[^}]*?invoke:) [^\n]+/, "$1 window.invokeResult,");
      return res.end(`${script}\nrenderResult(${process.env.GIGAAM_TEST_RESULT}); showPage('result');`);
    }
    res.end(file);
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const shot = async (name) => { if (out) await page.screenshot({ path: join(out, `${name}.png`) }); };
  const player = page.locator("#result-video-screen video");
  const button = (id) => page.locator(`#${id}`);
  const state = () => player.evaluate((v) => ({time: v.currentTime, paused: v.paused, volume: v.volume, speed: v.playbackRate}));
  const ready = () => page.waitForFunction(() => document.querySelector("#result-video-screen video")?.readyState >= 2);
  const until = (fn) => page.waitForFunction(fn);
  const selection = () => page.evaluate(() => getSelection().toString());
  const dragSelection = async (start, end) => {
    const firstBox = await start.boundingBox();
    const lastBox = await end.boundingBox();
    await page.mouse.move(firstBox.x + 1, firstBox.y + firstBox.height / 2);
    await page.mouse.down();
    await page.mouse.move(lastBox.x + lastBox.width - 1, lastBox.y + lastBox.height / 2, { steps: 8 });
    await page.mouse.up();
    return firstBox;
  };
  const geometry = async (stacked) => {
    await until(() => (document.querySelector(".app-shell").dataset.sidebarCollapsed === "true") === (innerWidth <= 960));
    const layout = await page.evaluate(() => {
      const box = (el) => el.getBoundingClientRect();
      const panel = document.querySelector(".result-main-card");
      const content = document.querySelector("#result-content");
      const video = document.querySelector("video");
      const visible = [...panel.querySelectorAll("button, select, input, video, #result-editor, #result-content pre")].filter((el) => el.offsetWidth && el.offsetHeight);
      const collisions = [];
      for (let i = 0; i < visible.length; i++) {
        const a = box(visible[i]);
        if (a.right > innerWidth + 1 || a.left < -1) collisions.push(`${visible[i].id} outside window`);
        for (const other of visible.slice(i + 1)) {
          if (content.contains(visible[i]) !== content.contains(other) && (content.contains(visible[i]) || content.contains(other))) continue;
          const b = box(other);
          if (Math.min(a.right, b.right) - Math.max(a.left, b.left) > 1 && Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) > 1) collisions.push(`${visible[i].id} / ${other.id}`);
        }
      }
      for (const el of [panel, content, document.querySelector(".main-scroll")]) {
        if (el.scrollWidth > el.clientWidth + 1) collisions.push(`${el.className} horizontal overflow`);
      }
      const rect = box(content);
      for (const control of content.querySelectorAll("#result-play-caret, #result-editor")) {
        const area = box(control);
        if (area.top < rect.top - 1 || area.bottom > rect.bottom + 1) collisions.push(`${control.id} clipped by transcript`);
      }
      const bounds = box(video);
      return { collisions, width: innerWidth, height: innerHeight, text: [rect.x, rect.y, rect.width, rect.height],
        video: [bounds.x, bounds.y, bounds.width, bounds.height], stacked: bounds.bottom <= rect.top + 1, side: bounds.right <= rect.left + 1,
        bottom: box(document.querySelector("#playback-bar")).bottom };
    });
    console.error("Layout", JSON.stringify(layout));
    assert.deepEqual(layout.collisions, []);
    assert.equal(stacked ? layout.stacked : layout.side, true);
    assert.ok(layout.text[3] >= 128 && layout.video[3] >= 105);
    assert.ok(layout.bottom <= layout.height + 1);
  };
  try {
    await page.goto(`http://127.0.0.1:${server.address().port}/`);
    await ready();
    assert.ok(received.includes(206), "webview performs real ranged media reads");
    assert.equal(await button("result-mode-video").getAttribute("aria-pressed"), "true");
    assert.equal(await player.evaluate((v) => v.videoWidth), 480);
    const second = page.locator(".transcript-word").nth(1);
    await second.click();
    await until(() => document.querySelector("video").currentTime >= 1.17 && !document.querySelector("video").paused);
    assert.equal(await page.locator(".transcript-word.active").textContent(), "начинается");
    await button("result-video-speed").selectOption("1.25");
    await button("result-video-volume").press("ArrowLeft");
    await button("result-mode-audio").click();
    assert.equal(await player.isVisible(), false);
    const playing = await state();
    assert.equal(playing.paused, false);
    await page.waitForFunction((initial) => document.querySelector("video").currentTime > initial + 0.1, playing.time);
    assert.ok(playing.time > 1.15 && playing.volume < 1 && playing.volume > 0);
    const expanded = (await button("result-content").boundingBox()).width;
    await button("result-mode-video").click();
    assert.ok((await button("result-content").boundingBox()).width < expanded);
    assert.equal((await state()).paused, false);
    await button("playback-toggle").click();
    await player.evaluate((v) => { if (!v.paused) throw Error("Playback was not paused"); });
    const paused = await state();
    await button("result-mode-audio").click();
    await button("result-mode-video").click();
    assert.deepEqual(await state(), paused);
    assert.equal(paused.speed, 1.25);
    const seek = button("playback-seek");
    await seek.press("Home");
    const track = await seek.boundingBox();
    await page.mouse.click(track.x + track.width * 0.41, track.y + track.height / 2);
    await until(() => document.querySelector(".transcript-fragment.active")?.dataset.startMs === "3000");
    assert.equal((await state()).paused, true);
    await page.locator(".transcript-fragment").first().click();
    await until(() => !document.querySelector("video").paused);
    assert.ok((await state()).time < 3.5);
    await button("playback-toggle").click();
    await page.mouse.click(track.x + track.width * 0.91, track.y + track.height / 2);
    await until(() => document.querySelector("#result-content").scrollTop > 100 && document.querySelector(".transcript-fragment.active"));
    const scroll = () => button("result-content").evaluate((element) => element.scrollTop);
    await button("result-content").evaluate((element) => { element.scrollTop = element.scrollHeight - element.clientHeight - 15; });
    const readPosition = await scroll();
    await button("result-mode-audio").click();
    await button("result-mode-video").click();
    assert.equal(await scroll(), readPosition);
    await seek.press("Home");
    await second.scrollIntoViewIfNeeded();
    const previousWidth = (await player.boundingBox()).width;
    await button("result-video-grip").press("ArrowRight");
    const keyboardSize = (await player.boundingBox()).width;
    assert.ok(keyboardSize > previousWidth);
    const handle = await button("result-video-grip").boundingBox();
    await page.mouse.move(handle.x + handle.width / 2, handle.y + handle.height / 2);
    await page.mouse.down();
    await page.mouse.move(handle.x + 82, handle.y + handle.height / 2, { steps: 4 });
    await page.mouse.up();
    assert.ok((await player.boundingBox()).width > keyboardSize + 50);
    await button("result-video-grip").dblclick();
    await button("result-video-grip").press("ArrowRight");
    if (await button("result-video-fullscreen").isVisible()) {
      await button("result-video-fullscreen").click();
      await until(() => document.fullscreenElement?.contains(document.querySelector("video")) && document.querySelector("video").controls);
      await page.evaluate(() => document.exitFullscreen());
      await until(() => !document.fullscreenElement);
      assert.equal((await state()).paused, true);
      console.error("Fullscreen: entered and returned");
    }
    if (await button("result-video-pip").isVisible()) {
      await button("result-video-pip").click();
      await until(() => document.pictureInPictureElement === document.querySelector("video") || document.querySelector("#result-feedback").classList.contains("visible"));
      if (await page.evaluate(() => Boolean(document.pictureInPictureElement))) {
        await button("result-video-pip").click();
        await until(() => !document.pictureInPictureElement);
        console.error("Picture-in-picture: entered and returned");
      } else console.error("Picture-in-picture: unavailable in headless mode");
    }
    const third = page.locator(".transcript-word").nth(2);
    await dragSelection(second, third);
    assert.match(await selection(), /начинается сейчас/);
    await until(() => !document.querySelector("#result-play-selection").disabled);
    await button("result-mode-audio").click();
    assert.match(await selection(), /начинается сейчас/);
    await shot("audio");
    await button("result-mode-video").click();
    await button("result-play-selection").click();
    await until(() => !document.querySelector("video").paused && document.querySelector(".transcript-word.active"));
    await shot("wide");
    await geometry(false);
    await button("playback-toggle").click();
    assert.equal((await state()).paused, true);
    await button("playback-toggle").click();
    await until(() => document.querySelector("video").paused && document.querySelector("video").currentTime === 2.8);
    await button("result-save-mp4").click();
    await until(() => document.querySelector("#result-feedback").textContent.includes("browser.mp4"));
    await page.setViewportSize({ width: 1024, height: 720 });
    await geometry(true);
    await shot("compact-ru");
    await button("result-text-scale-btn").click();
    const popup = await button("result-text-scale-popover").boundingBox();
    assert.ok(popup.x >= 0 && popup.x + popup.width <= 1024);
    await page.locator('#result-text-scale-popover [data-scale-value="200"]').click();
    await page.keyboard.press("Escape");
    await button("result-find").click();
    await button("result-find-input").fill("фрагмент");
    await geometry(true);
    await shot("find-200");
    await page.setViewportSize({ width: 1008, height: 681 });
    await geometry(true);
    assert.ok(await button("playback-bar").evaluate(el => {
      const scroll = el.closest(".main-scroll");
      return el.getBoundingClientRect().bottom <= scroll.getBoundingClientRect().bottom;
    }));
    await button("result-find-close").click();
    await button("result-text-scale-btn").click();
    await page.locator('#result-text-scale-popover [data-scale-value="100"]').click();
    await page.keyboard.press("Escape");
    await page.setViewportSize({ width: 700, height: 900 });
    await geometry(true);
    await shot("narrow");
    await button("result-edit-toggle").click();
    const editor = button("result-editor");
    await editor.press("Control+Home");
    await page.keyboard.insertText("Правка. ");
    await editor.evaluate((e) => { e.setSelectionRange(16, 33); e.scrollTop = 0; });
    await until(() => !document.querySelector("#result-save-mp4").disabled);
    const cursor = () => editor.evaluate((e) => [e.value, e.selectionStart, e.selectionEnd, e.scrollTop, document.activeElement === e]);
    const saved = await cursor();
    assert.match(saved[0], /^Правка\. /);
    await button("result-mode-audio").click();
    await button("result-mode-video").click();
    assert.deepEqual(await cursor(), saved);
    await shot("editor");
    await geometry(true);
    await editor.evaluate((e) => { e.scrollTop = 42; });
    const scrolled = await cursor();
    await button("result-mode-audio").click();
    await button("result-mode-video").click();
    assert.deepEqual(await cursor(), scrolled);
    if (await button("result-video-fullscreen").isVisible()) {
      await button("result-video-fullscreen").click();
      await until(() => document.fullscreenElement && document.querySelector("video").controls);
      await page.evaluate(() => document.exitFullscreen());
      await until(() => !document.fullscreenElement && document.activeElement === document.querySelector("#result-editor"));
      assert.deepEqual(await cursor(), scrolled);
      console.error("Fullscreen: editor focus, selection and scroll restored");
    }
    await page.setViewportSize({ width: 1008, height: 681 });
    await editor.press("Control+End");
    await geometry(true);
    await shot("compact-editor");
    await button("result-edit-toggle").click();
    await button("language-toggle").click();
    await until(() => document.querySelector("#result-mode-audio").textContent === "Audio only");
    assert.equal(await button("result").textContent(), "Result");
    await button("global-search").fill("Result");
    await button("global-search").press("Enter");
    await until(() => document.querySelector("#result-feedback").textContent.includes("Opened Result"));
    await page.setViewportSize({ width: 1024, height: 720 });
    await geometry(true);
    await shot("compact");
    await page.setViewportSize({ width: 480, height: 900 });
    await button("appearance-button").click();
    await button("appearance-button").click();
    await geometry(true);
    await page.evaluate(() => Promise.all(document.getAnimations().filter((a) => a instanceof CSSTransition).map((a) => a.finished.catch(() => {}))));
    await shot("portrait-dark");
    await page.setViewportSize({ width: 1440, height: 900 });
    await geometry(false);
    await button("result-mode-audio").click();
    const old = await player.elementHandle();
    await button("result-file-select").selectOption("1");
    await until(() => !document.querySelector("video") && document.querySelector(".transcript-word")?.dataset.fileId === "browser-audio");
    assert.equal(await old.evaluate((v) => v.paused && !v.getAttribute("src") && !v.isConnected), true);
    assert.equal(await button("result-video-tools").isVisible(), false);
    assert.equal(await button("result-save-mp4").isVisible(), false);
    const startBox = await dragSelection(second, third);
    await until(() => !document.querySelector("#result-play-selection").disabled);
    assert.match(await selection(), /начинается сейчас/);
    assert.deepEqual(await second.boundingBox(), startBox);
    assert.equal(await button("result-save-mp4").isVisible(), false, "cover art cannot be exported as a video");
    await shot("cover-selection");
    await button("result-file-select").selectOption("2");
    await until(() => document.querySelector("#result-video-screen audio")?.readyState >= 2);
    assert.equal(await button("result-video-modes").isVisible(), false);
    assert.match(await button("result-video-note").textContent(), /still available/);
    await second.click();
    await until(() => document.querySelector("audio").currentTime >= 1.17 && !document.querySelector("audio").paused);
    await button("playback-toggle").click();
    await shot("fallback");
    await button("result-file-select").selectOption("0");
    await ready();
    assert.equal(await button("result-mode-audio").getAttribute("aria-pressed"), "true");
    assert.match(await page.locator("#result-content pre").textContent(), /^Правка\. /);
    await button("result-mode-video").click();
    await button("playback-toggle").click();
    await until(() => !document.querySelector("video").paused);
    const prior = await player.elementHandle();
    await page.locator('.nav-item[data-page-target="processing"]').click();
    await until(() => !document.querySelector("video"));
    assert.equal(await prior.evaluate((v) => v.paused && !v.getAttribute("src") && !v.isConnected), true);
    assert.deepEqual(errors, []);
    console.error(`Result: ${received.length} media responses; IPC: ${requests.join(", ")}`);
  } catch (error) {
    await shot("error");
    console.error("Observed media statuses", received, "requests", requests, "page errors", errors);
    console.error("Selection", await page.evaluate(() => {
      const s = getSelection();
      return {text: s.toString(), anchor: s.anchorNode?.parentElement?.outerHTML.slice(0, 170),
        focus: s.focusNode?.parentElement?.outerHTML.slice(0, 170), active: document.activeElement?.outerHTML.slice(0, 170),
        wordStyles: [...document.querySelectorAll(".transcript-word")].map(w => [w.innerText, getComputedStyle(w).userSelect])};
    }));
    throw error;
  } finally {
    await browser.close();
    server.close();
    responses.close();
  }
}
