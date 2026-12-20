// Match the exact displayed text (including punctuation), not output paths or
// word labels. Both RegExp and DOM Range offsets are measured in UTF-16 units.
function findRanges(pre, query) {
  if (!query.trim()) return [];
  const literal = query.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const doc = pre.ownerDocument;
  const walker = doc.createTreeWalker(pre, 4); // NodeFilter.SHOW_TEXT
  let node = walker.nextNode();
  let base = 0;
  function seek(offset, start) {
    while (node && (offset > base + node.length || (start && offset === base + node.length))) {
      base += node.length;
      node = walker.nextNode();
    }
  }
  const ranges = [];
  for (const match of pre.textContent.matchAll(new RegExp(literal, "giu"))) {
    const range = doc.createRange();
    seek(match.index, true);
    range.setStart(node, match.index - base);
    const end = match.index + match[0].length;
    seek(end, false);
    range.setEnd(node, end - base);
    ranges.push(range);
  }
  return ranges;
}

export function setupTranscriptFind(doc, win, reveal) {
  const button = doc.querySelector("#result-find");
  if (!button) return null;
  const page = button.closest("[data-page]");
  const bar = doc.querySelector("#result-find-bar");
  const input = doc.querySelector("#result-find-input");
  const count = doc.querySelector("#result-find-count");
  const prev = doc.querySelector("#result-find-prev");
  const next = doc.querySelector("#result-find-next");
  const dismiss = doc.querySelector("#result-find-close");
  const registry = win.CSS.highlights;
  const events = new win.AbortController();
  const options = { signal: events.signal };
  let pre = null;
  let ranges = [];
  let index = 0;
  let selection = null;

  function localize() {
    const en = doc.documentElement.lang.startsWith("en");
    button.textContent = en ? "Find" : "Найти";
    input.placeholder = en ? "Find in transcript" : "Поиск по стенограмме";
    for (const [control, label] of [
      [button, `${input.placeholder} (Ctrl/⌘+F)`], [input, input.placeholder],
      [prev, en ? "Previous match (Shift+Enter)" : "Предыдущее совпадение (Shift+Enter)"],
      [next, en ? "Next match (Enter)" : "Следующее совпадение (Enter)"],
      [dismiss, en ? "Close search (Esc)" : "Закрыть поиск (Esc)"],
    ]) {
      control.title = label;
      control.setAttribute("aria-label", label);
    }
  }

  // Older WebViews: draw translucent rectangles in the scroll container,
  // outside the transcript. No splits, wrappers or changes to playback targets.
  const overlay = registry ? null : doc.createElement("div");
  const resize = overlay && new win.ResizeObserver(paintOverlay);
  function paintOverlay() {
    overlay.replaceChildren();
    if (!ranges.length) return;
    const origin = overlay.getBoundingClientRect();
    const fragment = doc.createDocumentFragment();
    for (const [i, range] of ranges.entries()) {
      for (const rect of range.getClientRects()) {
        const box = doc.createElement("span");
        box.dataset.match = String(i);
        if (i === index) box.className = "current";
        Object.assign(box.style, {
          left: `${rect.left - origin.left}px`, top: `${rect.top - origin.top}px`,
          width: `${rect.width}px`, height: `${rect.height}px`,
        });
        fragment.append(box);
      }
    }
    overlay.append(fragment);
  }

  function move(delta) {
    const total = ranges.length;
    index = total ? (index + delta + total) % total : 0;
    count.textContent = `${total ? index + 1 : 0} / ${total}`;
    next.disabled = prev.disabled = !total;
    if (!total) {
      registry?.delete("transcript-current");
      return;
    }
    if (registry) {
      const current = new win.Highlight(ranges[index]);
      current.priority = 1;
      registry.set("transcript-current", current);
    } else if (delta) {
      for (const box of overlay.querySelectorAll(".current")) box.classList.remove("current");
      for (const box of overlay.querySelectorAll(`[data-match="${index}"]`)) box.classList.add("current");
    }
    reveal(ranges[index]);
  }

  function refresh(keepIndex = false) {
    ranges = pre && !bar.hidden ? findRanges(pre, input.value) : [];
    if (!keepIndex || index >= ranges.length) index = 0;
    if (registry && ranges.length) {
      const matches = new win.Highlight();
      for (const range of ranges) matches.add(range);
      registry.set("transcript-matches", matches);
    } else registry?.delete("transcript-matches");
    if (overlay) {
      resize.disconnect();
      overlay.remove();
      if (ranges.length) {
        overlay.className = "find-overlay";
        overlay.setAttribute("aria-hidden", "true");
        pre.after(overlay);
        resize.observe(pre);
        paintOverlay();
      }
    }
    move(0);
  }

  function open() {
    const selected = win.getSelection();
    if (!selected.isCollapsed && pre.contains(selected.anchorNode) && pre.contains(selected.focusNode)) {
      selection = [selected.anchorNode, selected.anchorOffset, selected.focusNode, selected.focusOffset];
    }
    if (bar.hidden) {
      bar.hidden = false;
      button.setAttribute("aria-expanded", "true");
      refresh();
    }
    input.focus();
    input.select();
  }

  function close() {
    bar.hidden = true;
    button.setAttribute("aria-expanded", "false");
    input.value = "";
    refresh();
    if (pre) {
      button.focus({ preventScroll: true });
      if (selection && win.getSelection().isCollapsed) win.getSelection().setBaseAndExtent(...selection);
    }
    selection = null;
  }

  function keydown(event) {
    if (page.hidden || !pre || event.isComposing || event.defaultPrevented) return;
    if ((event.ctrlKey || event.metaKey) && !event.altKey && (event.code === "KeyF" || event.key.toLowerCase() === "f")) {
      event.preventDefault();
      open();
    } else if (!bar.hidden && event.key === "Escape") {
      event.preventDefault();
      close();
    } else if (event.target === input && event.key === "Enter") {
      event.preventDefault();
      move(event.shiftKey ? -1 : 1);
    }
  }

  button.addEventListener("mousedown", (event) => event.preventDefault(), options);
  button.addEventListener("click", open, options);
  input.addEventListener("input", () => refresh(), options);
  prev.addEventListener("click", () => move(-1), options);
  next.addEventListener("click", () => move(1), options);
  dismiss.addEventListener("click", close, options);
  doc.addEventListener("keydown", keydown, options);
  localize();
  return {
    localize,
    hasMatches: () => ranges.length > 0,
    setText(element) {
      const sameText = !bar.hidden && pre && element && pre.textContent === element.textContent;
      pre = element;
      selection = null;
      button.disabled = !pre;
      if (!pre) close();
      else if (!bar.hidden) refresh(sameText);
    },
    destroy() {
      events.abort();
      pre = null;
      close();
    },
  };
}
