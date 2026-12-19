// Only known stages and numeric counters may reach the clipboard. Messages can
// contain local paths, private import URLs or errors returned by a provider.
const stages = new Map(Object.entries({
  preparing: ["Подготовка", "Preparing"],
  downloading_model: ["Скачивание модели", "Downloading model"],
  downloading_speaker_model: ["Скачивание модели диаризации", "Downloading speaker model"],
  verifying_model: ["Проверка SHA-256", "Verifying SHA-256"],
  loading_model: ["Загрузка модели с диска в память", "Loading model into memory"],
  transcribing: ["Распознавание", "Transcribing"],
  diarizing: ["Определение говорящих", "Identifying speakers"],
  saving: ["Сохранение", "Saving"],
  completed: ["Готово", "Completed"],
  failed: ["Ошибка обработки", "Processing failed"],
  cancelled: ["Отменено", "Cancelled"],
}));

export function logEntry({ stage, percent, bytes_done, bytes_total }, english, fileNumber) {
  const label = stages.get(stage)?.[Number(english)];
  if (!label) return null;
  const file = Number.isSafeInteger(fileNumber) && fileNumber > 0 ? `#${fileNumber} · ` : "";
  const value = Number.isFinite(percent) ? ` · ${Math.floor(Math.max(0, Math.min(percent, 100)))}%` : "";
  const mib = (bytes) => (bytes / 1_048_576).toFixed(1);
  const total = Number.isSafeInteger(bytes_total) && bytes_total > 0 ? ` / ${mib(bytes_total)}` : "";
  const bytes = Number.isSafeInteger(bytes_done) && bytes_done >= 0
    ? ` · ${mib(bytes_done)}${total} ${english ? "MiB" : "МиБ"}` : "";
  return file + label + bytes + value;
}

export function setupProcessingLog(document, copyText, library = false) {
  const log = document.querySelector(library ? "#library-log" : "#processing-log");
  const output = log.querySelector("pre");
  const copy = log.querySelector("button");
  const english = () => document.documentElement.lang === "en";
  let previous;
  let started;
  let timer;
  let lastChange;
  const summary = log.querySelector("summary");
  function localize() {
    const elapsed = Math.floor((performance.now() - lastChange) / 1000);
    const stale = timer !== undefined && elapsed >= 10;
    const title = english()
      ? (library ? "Download log" : "Processing log") + (stale ? ` · No progress update for ${elapsed} s` : "")
      : (library ? "Журнал загрузки" : "Журнал обработки") + (stale ? ` · Нет обновлений ${elapsed} с` : "");
    if (summary.textContent !== title) summary.textContent = title;
    const label = english() ? "Copy log" : "Скопировать журнал";
    if (copy.textContent !== label) copy.textContent = label;
  }
  copy.addEventListener("click", () => copyText(output.textContent, english() ? "Log copied" : "Журнал скопирован"));
  function update(payload, fileNumber) {
    const entry = logEntry(payload, english(), fileNumber);
    if (!entry || entry === previous?.entry) return;
    const follow = !log.open || output.scrollHeight - output.clientHeight - output.scrollTop < 2;
    lastChange = performance.now();
    const seconds = Math.floor((lastChange - started) / 1000);
    localize();
    const time = `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
    const line = `${time}  ${entry}\n`;
    // Keep transitions even for large transfers with thousands of updates.
    if (previous?.stage === payload.stage && previous.fileNumber === fileNumber) {
      output.lastChild.data = line;
    } else {
      output.append(document.createTextNode(line));
    }
    previous = { entry, stage: payload.stage, fileNumber };
    if (output.childNodes.length > 500) output.firstChild.remove();
    if (follow) output.scrollTop = output.scrollHeight;
  }
  return {
    localize, update,
    start() {
      output.replaceChildren();
      started = performance.now();
      previous = null;
      copy.disabled = false;
      update({ stage: "preparing" });
      timer ??= setInterval(localize, 1000);
    },
    finish() {
      clearInterval(timer);
      timer = undefined;
      localize();
    },
  };
}
