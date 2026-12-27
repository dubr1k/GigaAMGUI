// One media clock for both video modes. Keeping the same element avoids
// starting a second decoder, losing a selection or resetting playback speed.
import { captureScrollAnchor, restoreScrollAnchor } from "./reading.js";

const MODE_KEY = "gigaam-desktop-result-video-mode";
const TEXT = {
  ru: {
    video: "Видео", audio: "Только аудио", mode: "Режим воспроизведения", volume: "Громкость", speed: "Скорость",
    resize: "Изменить размер видео стрелками или перетаскиванием", fullscreen: "На весь экран", pip: "Картинка в картинке",
    restore: "Вернуть видео", select: "Выделите фрагмент текста",
    selection: "Проиграть выделение", save: "Сохранить MP4", saving: "Сохраняем…", saved: (name) => `Фрагмент сохранён: ${name}`,
    unsupported: "Видеодорожка не поддерживается. Доступно воспроизведение звука.",
    video_unavailable: "Не удалось открыть видео. Попробуйте воспроизвести звук.",
    source_unavailable: "Исходник не найден или изменён. Выберите исходный файл.",
    invalid_clip: "Выберите фрагмент в пределах записи.", clip_exists: "Такой файл уже есть. Выберите другое имя.",
    export_busy: "Дождитесь завершения текущего задания.", export_failed: "Не удалось сохранить MP4. Проверьте формат исходника, права доступа и место на диске.",
    display_error: "Этот режим просмотра недоступен. Видео осталось в окне приложения.",
  },
  en: {
    video: "Video", audio: "Audio only", mode: "Playback mode", volume: "Volume", speed: "Playback speed",
    resize: "Resize video by dragging or using the arrow keys", fullscreen: "Full screen", pip: "Picture in picture",
    restore: "Return video", select: "Select part of the transcript",
    selection: "Play selection", save: "Save MP4", saving: "Saving…", saved: (name) => `Clip saved: ${name}`,
    unsupported: "This video track is not supported. Audio playback is still available.",
    video_unavailable: "Could not open video. Try playing the audio instead.",
    source_unavailable: "The source was moved or changed. Choose the original file.",
    invalid_clip: "Select a clip within the recording.", clip_exists: "This file already exists. Choose a different name.",
    export_busy: "Wait for the current job to finish.", export_failed: "Could not save MP4. Check the source format, permissions and available space.",
    display_error: "This display mode is unavailable. The video is still in the app.",
  },
};

// Offsets are UTF-16 in both the editor and rendered text. Walk changes
// backwards so duplicate phrases never resolve to the first occurrence.
export function selectedInterval(file, ranges, from, to) {
  const { transcript, draft, edits = [] } = file;
  if (!(from < to) || !/[\p{L}\p{N}]/u.test((draft ?? transcript).slice(from, to))) return null;
  for (let i = edits.length - 1; i >= 0; i--) {
    const edit = edits[i];
    if (from >= edit.to) from -= edit.delta;
    else if (from > edit.from) from = edit.from;
    if (to > edit.to) to -= edit.delta;
    else if (to > edit.from) to = edit.to - edit.delta;
  }
  if (from >= to) return null;
  let low = 0;
  let high = ranges.length;
  while (low < high) {
    const mid = (low + high) >>> 1;
    if (ranges[mid].to <= from) low = mid + 1;
    else high = mid;
  }
  let startMs = Infinity;
  let endMs = 0;
  for (let i = low; i < ranges.length && ranges[i].from < to; i++) {
    const range = ranges[i];
    if ((from > range.from || to < range.to || range.origin === "fragment") &&
        !/[\p{L}\p{N}]/u.test(transcript.slice(Math.max(from, range.from), Math.min(to, range.to)))) continue;
    startMs = Math.min(startMs, range.startMs);
    endMs = Math.max(endMs, range.endMs);
  }
  return startMs < endMs ? { startMs, endMs } : null;
}

// Retain the timing of surviving text without assigning invented times to
// inserted content. Only called when leaving the editor, not on each input.
export function editedTimings(ranges, edits) {
  if (!edits.length) return ranges;
  const visible = [];
  for (const range of ranges) {
    let { from, to } = range;
    for (const edit of edits) {
      if (to <= edit.from) continue;
      const oldEnd = edit.to - edit.delta;
      if (from >= oldEnd) from += edit.delta;
      else if (from >= edit.from) from = edit.to;
      to = to <= oldEnd ? edit.from : to + edit.delta;
      if (from >= to) break;
    }
    if (from < to) visible.push({ ...range, from, to });
  }
  return visible;
}

function selectionOffsets(win, surface) {
  const editor = surface.editor;
  if (editor) return [editor.selectionStart, editor.selectionEnd];
  const selection = win.getSelection();
  if (!selection?.rangeCount || selection.isCollapsed) return null;
  const pre = surface.dom.content.querySelector("pre");
  const range = selection.getRangeAt(0);
  if (!pre?.contains(range.commonAncestorContainer)) return null;
  // Count within a single paragraph, not a copy of every preceding page
  // on each mouse movement in a long transcript.
  function offset(node, index) {
    const parent = node.nodeType === 3 ? node.parentElement : node;
    const paragraph = parent.closest(".transcript-paragraph");
    const before = range.cloneRange();
    before.selectNodeContents(paragraph || pre);
    before.setEnd(node, index);
    return Number(paragraph?.dataset.textOffset || 0) + before.toString().length;
  }
  return [offset(range.startContainer, range.startOffset), offset(range.endContainer, range.endOffset)];
}

function setupResize(grid, grip, on, win) {
  let share = 43;
  const stacked = () => win.getComputedStyle(grid).getPropertyValue("--stacked").trim() === "1";
  const resize = (percent) => {
    share = Math.max(25, Math.min(65, Math.round(percent)));
    grip.setAttribute("aria-valuenow", String(share));
    grid.style.setProperty("--video-share", `${share}%`);
  };
  const orientation = () => grip.setAttribute("aria-orientation", stacked() ? "horizontal" : "vertical");
  on(win, "resize", orientation);
  on(grip, "focus", orientation);
  on(grip, "pointerdown", (event) => {
    event.preventDefault();
    grip.setPointerCapture(event.pointerId);
  });
  on(grip, "pointermove", (event) => {
    if (!grip.hasPointerCapture(event.pointerId)) return;
    const rect = grid.getBoundingClientRect();
    resize(100 * (stacked() ? (event.clientY - rect.top) / rect.height : (event.clientX - rect.left) / rect.width));
  });
  on(grip, "dblclick", () => resize(43));
  on(grip, "keydown", (event) => {
    const value = { ArrowLeft: share - 3, ArrowRight: share + 3, ArrowUp: share - 3, ArrowDown: share + 3, Home: 25, End: 65 }[event.key];
    if (value !== undefined) { event.preventDefault(); resize(value); }
  });
  return orientation;
}

export function setupResultMedia({ doc, win, surface, call, showToast, currentFile, publish, playRange, toggle, reportSource }) {
  const query = (id) => doc.querySelector(`#${id}`);
  const grid = query("result-workspace");
  if (!grid) return null;
  const toolbar = query("result-media-toolbar");
  const tools = query("result-video-tools");
  const modes = query("result-video-modes");
  const screen = query("result-video-screen");
  // WebKitGTK's native fullscreen video plane can stay black while audio
  // plays. Fullscreen the containing layer there; keep WebView2's player.
  const linux = win.navigator.userAgent.includes("Linux");
  const fullscreenTarget = () => linux ? screen : video;
  const grip = query("result-video-grip");
  const videoButton = query("result-mode-video");
  const audioButton = query("result-mode-audio");
  const volume = query("result-video-volume");
  const speed = query("result-video-speed");
  const full = query("result-video-fullscreen");
  const pip = query("result-video-pip");
  const playSelection = query("result-play-selection");
  const save = query("result-save-mp4");
  const interval = query("result-selection-time");
  const note = query("result-video-note");
  const texts = () => doc.documentElement.lang.startsWith("en") ? TEXT.en : TEXT.ru;
  const events = new AbortController();
  const on = (target, type, fn) => target.addEventListener(type, fn, { signal: events.signal });
  const orientation = setupResize(grid, grip, on, win);
  let preferred = "video";
  try { if (win.localStorage.getItem(MODE_KEY) === "audio") preferred = "audio"; } catch { /* session only */ }
  let sequence = 0;
  let session = null;
  let video = null;
  let clip = null;
  let stopAt = null;
  let playAfterSeek = false;
  let frame = 0;
  let selectionFrame = 0;

  function label(button, text) {
    button.setAttribute("aria-label", text);
    button.title = text;
  }

  function controls() {
    const words = texts();
    const hasVideo = Boolean(session?.url);
    const visible = Boolean(video && !session.fallback && preferred === "video");
    toolbar.hidden = !hasVideo && !clip;
    tools.hidden = !video;
    modes.hidden = Boolean(session?.fallback);
    videoButton.setAttribute("aria-pressed", String(visible));
    audioButton.setAttribute("aria-pressed", String(!visible));
    full.hidden = !visible || !doc.fullscreenEnabled || !fullscreenTarget().requestFullscreen;
    pip.hidden = !visible || !doc.pictureInPictureEnabled || !video?.requestPictureInPicture;
    label(pip, video && doc.pictureInPictureElement === video ? words.restore : words.pip);
    grid.dataset.video = String(visible);
    screen.hidden = grip.hidden = !visible;
    if (visible) orientation();
    playSelection.disabled = !clip;
    playSelection.title = clip ? words.selection : words.select;
    save.hidden = !hasVideo;
    save.disabled = !clip || Boolean(session?.saving);
    save.textContent = session?.saving ? words.saving : words.save;
    save.title = clip ? words.save : words.select;
    interval.textContent = clip ? `${((clip.endMs - clip.startMs) / 1000).toLocaleString(doc.documentElement.lang, { maximumFractionDigits: 2 })} ${words === TEXT.ru ? "с" : "s"}` : "";
    note.hidden = !session?.notice;
    note.textContent = session?.notice ? words[session.notice] : "";
  }

  function localize() {
    query("result-feedback").classList.remove("visible");
    const words = texts();
    label(modes, words.mode);
    videoButton.textContent = words.video;
    audioButton.textContent = words.audio;
    label(volume, words.volume);
    label(speed, words.speed);
    label(grip, words.resize);
    label(full, words.fullscreen);
    playSelection.textContent = words.selection;
    if (video) video.setAttribute("aria-label", session.fallback ? words.audio : words.video);
    controls();
  }

  function updateSelection() {
    const offsets = session && surface.fileId ? selectionOffsets(win, surface) : null;
    const next = offsets ? selectedInterval(currentFile(), surface.ranges, ...offsets) : null;
    if (clip?.startMs === next?.startMs && clip?.endMs === next?.endMs) return;
    clip = next;
    controls();
  }

  function queueSelection() {
    if (selectionFrame) return;
    selectionFrame = win.requestAnimationFrame(() => { selectionFrame = 0; updateSelection(); });
  }

  function restoreWindow(element) {
    if (doc.pictureInPictureElement === element) void doc.exitPictureInPicture().catch(() => {});
    if (doc.fullscreenElement?.contains(element)) void doc.exitFullscreen().catch(() => {});
  }

  function setMode(mode) {
    if (!video || preferred === mode) return;
    const editing = Boolean(surface.editor);
    const scroller = surface.editor || surface.dom.scroller;
    const { scrollTop, scrollHeight } = scroller;
    const last = session.scroll;
    const returning = last && last.editing === editing && last.top === scrollTop && last.height === scrollHeight;
    const anchor = !editing && !returning && captureScrollAnchor(scroller, scroller.querySelectorAll(".transcript-paragraph"));
    if (mode === "audio") restoreWindow(video);
    preferred = mode;
    try { win.localStorage.setItem(MODE_KEY, mode); } catch { /* session only */ }
    controls();
    // A taller or wider pane can clamp the scroll position at its bottom.
    // Restore the exact previous position on return unless the reader moved.
    if (returning && last.scrollHeight === scroller.scrollHeight) scroller.scrollTop = last.scrollTop;
    else if (!anchor || !restoreScrollAnchor(scroller, anchor)) scroller.scrollTop = scrollTop;
    session.scroll = { editing, scrollTop, scrollHeight, top: scroller.scrollTop, height: scroller.scrollHeight };
    if (!editing) surface.expectedScroll = scroller.scrollTop;
  }

  function detach() {
    win.cancelAnimationFrame(frame);
    frame = 0;
    stopAt = null;
    playAfterSeek = false;
    const old = video;
    video = null;
    if (old) {
      restoreWindow(old);
      old.pause();
      old.removeAttribute("src");
      old.load();
      old.remove();
    }
  }

  function close() {
    const old = session;
    session = null;
    query("result-feedback").classList.remove("visible");
    detach();
    clip = null;
    controls();
    if (old) void call("release_result_video", old.args).catch(() => {});
  }

  function audioFallback(element) {
    if (element !== video) return;
    const playing = surface.state === "playing";
    const endMs = stopAt;
    detach();
    session.notice = "unsupported";
    // System decoders vary (notably GStreamer plug-ins). Prefer the bounded,
    // seekable PCM stream; if the media connection itself is unavailable the
    // existing native audio player is still usable.
    if (!session.fallback) {
      session.fallback = true;
      attach(`${session.url}/audio`, true);
    } else controls();
    if (playing) void playRange(surface, surface.positionMs, { endMs, follow: false });
  }

  function synchronize() {
    if (!video || !video.readyState || video.seeking || playAfterSeek) return;
    let ms = Math.round(video.currentTime * 1000);
    if (stopAt !== null && ms >= stopAt) {
      ms = stopAt;
      stopAt = surface.untilMs = null;
      video.pause();
      setPosition(ms);
    }
    const state = video.ended ? "ended" : !video.paused ? "playing" : surface.state === "stopped" ? "stopped" : "paused";
    if (surface.positionMs !== ms || surface.state !== state) publish(ms, state);
  }

  function tick() {
    frame = 0;
    if (video && (stopAt !== null || Math.abs(video.currentTime * 1000 - surface.positionMs) >= 32)) synchronize();
    if (video && !video.paused) frame = win.requestAnimationFrame(tick);
  }

  function attach(url, audio = false) {
    const element = doc.createElement(audio ? "audio" : "video");
    video = element;
    element.playsInline = true;
    element.preload = "metadata";
    element.disableRemotePlayback = true;
    element.volume = Number(volume.value);
    element.defaultPlaybackRate = element.playbackRate = Number(speed.value);
    element.setAttribute("aria-label", audio ? texts().audio : texts().video);
    const listen = (event, fn) => element.addEventListener(event, () => { if (video === element) fn(); });
    listen("error", () => audioFallback(element));
    listen("loadeddata", () => {
      if (!audio && (!element.videoWidth || element.audioTracks?.length === 0)) audioFallback(element);
    });
    listen("loadedmetadata", () => {
      if (Number.isFinite(element.duration) && element.duration > 0) surface.durationMs = Math.round(element.duration * 1000);
      if (surface.positionMs > 0) setPosition(surface.positionMs);
      publish(surface.positionMs, surface.state);
    });
    listen("playing", () => { if (!frame) tick(); });
    listen("seeked", () => {
      if (element.seeking) return;
      if (playAfterSeek) {
        playAfterSeek = false;
        void startPlayback(element);
      }
      synchronize();
    });
    for (const type of ["timeupdate", "pause", "ended"]) listen(type, synchronize);
    listen("volumechange", () => { volume.value = String(element.muted ? 0 : element.volume); });
    listen("ratechange", () => {
      const rate = String(element.playbackRate);
      speed.value = rate;
      // The system fullscreen player may offer rates beyond our presets.
      if (!speed.value) {
        const option = doc.createElement("option");
        option.value = rate;
        option.textContent = `${rate}×`;
        speed.append(option);
        speed.value = rate;
      }
    });
    listen("click", () => { if (!element.controls) void toggle(surface); });
    listen("enterpictureinpicture", controls);
    listen("leavepictureinpicture", controls);
    screen.append(element);
    element.src = url;
    controls();
  }

  function open(fileId) {
    close();
    if (!fileId) return;
    const item = { args: { fileId, ticket: ++sequence } };
    session = item;
    queueSelection();
    item.pending = call("open_result_video", item.args).then((url) => {
      if (!url) return;
      if (session !== item) { void call("release_result_video", item.args).catch(() => {}); return; }
      item.url = url;
      attach(url);
    }).catch((error) => {
      if (session !== item || error === "video_closed") return;
      if (error === "source_unavailable") reportSource(error);
      else { item.notice = "video_unavailable"; controls(); }
    }).finally(() => { item.pending = null; });
  }

  // WebKitGTK also implements a rate change as a synchronous GStreamer
  // seek. During software playback the video thread can be waiting on
  // this very UI thread to paint. Release it before either kind of seek.
  function pauseForSeek() {
    if (linux && video.videoWidth && !video.paused) {
      playAfterSeek = true;
      video.pause();
    }
  }

  function setPosition(ms) {
    if (Math.round(video.currentTime * 1000) === ms) return;
    pauseForSeek();
    video.currentTime = ms / 1000;
  }

  function play(startMs, endMs) {
    stopAt = endMs ?? null;
    setPosition(startMs);
    // On resume WebKitGTK applies the playback rate by seeking to the
    // current frame. Finish the word seek first, or both seeks can race.
    if (video.paused && video.seeking) playAfterSeek = true;
    if (!playAfterSeek) return startPlayback(video);
  }

  async function startPlayback(element) {
    try { await element.play(); }
    catch (error) {
      if (error.name !== "AbortError" && element === video) audioFallback(element);
    }
  }

  function pause() {
    playAfterSeek = false;
    video?.pause();
  }

  function seek(ms) {
    stopAt = surface.untilMs = null;
    setPosition(ms);
    publish(ms, video.paused && !playAfterSeek ? "paused" : "playing");
  }

  async function saveClip() {
    if (!clip || !session?.url || session.saving) return;
    const item = session;
    item.saving = true;
    controls();
    try {
      const name = await call("export_video_clip", { ...item.args, ...clip });
      if (name && item === session) showToast?.(texts().saved(name));
    } catch (error) {
      if (item === session && error !== "video_closed") showToast?.(texts()[error] || texts().export_failed);
    } finally {
      item.saving = false;
      if (item === session) controls();
    }
  }

  on(toolbar, "mousedown", (event) => { if (event.target.closest("button")) event.preventDefault(); });
  on(videoButton, "click", () => setMode("video"));
  on(audioButton, "click", () => setMode("audio"));
  on(volume, "input", () => { if (video) { video.muted = false; video.volume = Number(volume.value); } });
  on(speed, "change", () => {
    const rate = Number(speed.value);
    if (!video || video.playbackRate === rate) return;
    pauseForSeek();
    video.playbackRate = rate;
    // The DOM pause event can precede GStreamer's PAUSED state. Wait for
    // seeked at the current position; never replace an in-flight word seek.
    if (playAfterSeek && !video.seeking) video.currentTime = Math.round(video.currentTime * 1000) / 1000;
  });
  on(doc, "fullscreenchange", () => {
    if (!video) return;
    video.controls = Boolean(doc.fullscreenElement?.contains(video));
    if (doc.fullscreenElement || !session.editorPosition) return;
    const { editor, top, outer } = session.editorPosition;
    session.editorPosition = null;
    if (surface.editor === editor) {
      editor.focus({ preventScroll: true });
      editor.scrollTop = top;
      surface.dom.scroller.scrollTop = outer;
    }
  });
  on(full, "click", async () => {
    const { editor } = surface;
    const item = session;
    if (editor && editor === doc.activeElement) {
      item.editorPosition = { editor, top: editor.scrollTop, outer: surface.dom.scroller.scrollTop };
    }
    try { await fullscreenTarget().requestFullscreen(); }
    catch {
      item.editorPosition = null;
      if (item === session) showToast?.(texts().display_error);
    }
  });
  on(pip, "click", async () => {
    try {
      if (doc.pictureInPictureElement === video) await doc.exitPictureInPicture();
      else await video?.requestPictureInPicture();
    } catch { showToast?.(texts().display_error); }
  });
  on(doc, "selectionchange", queueSelection);
  for (const name of ["select", "input", "keyup", "mouseup"]) on(surface.dom.content, name, queueSelection);
  on(playSelection, "click", () => { if (clip) void playRange(surface, clip.startMs, { endMs: clip.endMs }); });
  on(save, "click", () => void saveClip());
  localize();
  return {
    open, close, localize, updateSelection, play, seek,
    get pending() { return session?.pending; },
    get active() { return Boolean(video); },
    pause,
    stop() { stopAt = null; pause(); if (video) setPosition(0); },
    destroy() { events.abort(); win.cancelAnimationFrame(selectionFrame); close(); },
  };
}
