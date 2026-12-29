const STORAGE_KEY = "gigaam-desktop-processing-history-v1";

const STATUS_LABELS = {
  processing: "В обработке",
  completed: "Готово",
  failed: "Ошибка",
  cancelled: "Отменено",
  interrupted: "Прервано / исход неизвестен",
};

const dateFormatter = new Intl.DateTimeFormat("ru-RU", {
  day: "2-digit", month: "2-digit", year: "numeric", hour: "2-digit", minute: "2-digit",
});

function filename(path, importedFiles) {
  if (importedFiles.has(path)) return "Импортированная запись";
  return path.split(/[\\/]/).pop() || "Файл";
}

function validEntry(entry) {
  return entry && typeof entry === "object"
    && typeof entry.id === "string" && entry.id.length > 0
    && Array.isArray(entry.files) && entry.files.length > 0
    && entry.files.every((name) => typeof name === "string" && name.length > 0 && !/[\\/]/.test(name))
    && Object.hasOwn(STATUS_LABELS, entry.status)
    && Number.isFinite(entry.startedAt) && Math.abs(entry.startedAt) <= 8.64e15
    && (entry.durationMs === null || (Number.isFinite(entry.durationMs) && entry.durationMs >= 0));
}

export function confirmedResult(result, { inputs, podcast, formats }) {
  const files = result?.files;
  if (!Array.isArray(files) || files.length !== (podcast ? 1 : inputs.length)) return false;
  if (podcast) {
    const file = files[0];
    if (inputs.length < 2 || file?.file_id || !Array.isArray(file?.tracks)
        || file.tracks.length !== inputs.length || !inputs.every((path, i) => file.tracks[i] === path)
        || typeof file.transcript !== "string" || !file.transcript.trim()) return false;
    if (formats && (file.outputs?.length !== formats.length
        || !formats.every((format, i) => file.outputs[i]?.format === format))) return false;
  }
  return files.every((file, index) => file && (podcast || file.input_path === inputs[index])
    && typeof file.transcript === "string" && Array.isArray(file.outputs) && file.outputs.length > 0
    && file.outputs.every((output) => output && typeof output.format === "string"
      && typeof output.path === "string" && output.path.length > 0));
}

function durationLabel(milliseconds) {
  if (milliseconds === null) return "—";
  const seconds = Math.floor(milliseconds / 1000);
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const remainder = String(seconds % 60).padStart(2, "0");
  return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${remainder}` : `${minutes}:${remainder}`;
}

/**
 * Only filenames and job metadata are persisted. Results and input paths remain
 * in memory for this window; a saved output is never read or recreated here.
 */
export function createHistoryStore(options = {}) {
  let storage;
  try {
    storage = Object.hasOwn(options, "storage") ? options.storage : globalThis.localStorage;
  } catch {
    storage = null;
  }
  const now = options.now || Date.now;
  const monotonicNow = options.monotonicNow || (() => globalThis.performance.now());
  const active = new Map();
  const results = new Map();
  let entries = [];
  let writable = Boolean(storage);
  let storageProblem = writable ? "" : "Журнал доступен только до закрытия окна: локальное хранилище недоступно.";

  function persist() {
    if (!writable) return;
    try {
      // Construct a strict allowlist rather than serializing results or errors.
      const records = entries.map(({ id, files, status, startedAt, durationMs }) => ({
        id, files, status, startedAt, durationMs,
      }));
      storage.setItem(STORAGE_KEY, JSON.stringify({ version: 1, records }));
      storageProblem = "";
    } catch {
      storageProblem = "Не удалось сохранить журнал. Изменения могут исчезнуть после закрытия окна.";
    }
  }

  if (storage) {
    try {
      const raw = storage.getItem(STORAGE_KEY);
      if (raw !== null) {
        const data = JSON.parse(raw);
        if (data?.version !== 1 || !Array.isArray(data.records)
            || !data.records.every(validEntry)
            || new Set(data.records.map((entry) => entry.id)).size !== data.records.length) {
          throw new Error("Invalid history");
        }
        // Discard unknown fields from storage and never carry them into a new save.
        entries = data.records.map(({ id, files, status, startedAt, durationMs }) => ({
          id, files, status, startedAt, durationMs,
        }));
        let interrupted = false;
        for (const entry of entries) {
          if (entry.status === "processing") {
            entry.status = "interrupted";
            entry.durationMs = null;
            interrupted = true;
          }
        }
        if (interrupted) persist();
      }
    } catch {
      // Do not overwrite a damaged or newer history format without user consent.
      writable = false;
      storageProblem = "Не удалось прочитать сохранённый журнал. Новые записи доступны только до закрытия окна; очистка удалит старый журнал.";
    }
  }

  function finish(id, status, result) {
    const running = active.get(id);
    const entry = entries.find((item) => item.id === id);
    if (!running || !entry || entry.status !== "processing") return false;
    let elapsed = null;
    try {
      if (running.started !== null) {
        const measured = monotonicNow() - running.started;
        if (Number.isFinite(measured) && measured >= 0) elapsed = Math.round(measured);
      }
    } catch {
      // Duration is optional; the processing outcome must remain available.
    }
    entry.status = status;
    entry.durationMs = elapsed;
    if (result) results.set(id, result);
    active.delete(id);
    persist();
    return true;
  }

  return {
    start(id, inputs, importedFiles = new Set(), { podcast = false, formats } = {}) {
      if (typeof id !== "string" || !id || !Array.isArray(inputs) || !inputs.length
          || inputs.some((path) => typeof path !== "string" || !path)
          || entries.some((entry) => entry.id === id)) return false;
      const startedAt = now();
      let started = null;
      try {
        const tick = monotonicNow();
        if (Number.isFinite(tick)) started = tick;
      } catch {
        // Processing can still be recorded without an elapsed time.
      }
      const names = inputs.map((path) => filename(path, importedFiles));
      entries.unshift({ id, files: names, status: "processing", startedAt, durationMs: null });
      active.set(id, { inputs: [...inputs], podcast, formats, started });
      persist();
      return true;
    },
    complete(id, result) {
      const running = active.get(id);
      if (!running) return false;
      if (!confirmedResult(result, running)) return finish(id, "interrupted");
      return finish(id, "completed", result);
    },
    fail(id, error, { cancelRequested = false } = {}) {
      const message = error instanceof Error ? error.message : String(error);
      const firstLine = message.split(/\r?\n/, 1)[0];
      const status = firstLine === "Задание отменено" ? "cancelled"
        : cancelRequested ? "interrupted" : "failed";
      return finish(id, status);
    },
    entries({ filter = "all", query = "" } = {}) {
      const needle = query.trim().toLocaleLowerCase("ru");
      return entries.filter((entry) => {
        if (filter !== "all" && entry.status !== filter) return false;
        if (!needle) return true;
        const searchable = [...entry.files, STATUS_LABELS[entry.status], dateFormatter.format(entry.startedAt)];
        return searchable.some((value) => value.toLocaleLowerCase("ru").includes(needle));
      }).map((entry) => ({ ...entry, files: [...entry.files] }));
    },
    result(id) { return results.get(id); },
    hasActive() { return active.size > 0; },
    storageProblem() { return storageProblem; },
    clear() {
      if (active.size) return false;
      const evicted = [...results.values()];
      entries = [];
      results.clear();
      if (evicted.length && typeof options.onEvict === "function") {
        try { options.onEvict(evicted); } catch { /* playback cleanup must not block clearing */ }
      }
      try {
        if (!storage) throw new Error("Storage unavailable");
        storage.removeItem(STORAGE_KEY);
        writable = true;
        storageProblem = "";
      } catch {
        writable = false;
        storageProblem = "Не удалось очистить сохранённый журнал. Записи в этом окне удалены.";
      }
      return true;
    },
  };
}

export function setupHistory({ onOpenResult, showToast, onEvict } = {}) {
  let store;
  let render;
  function reportFailure() {
    try {
      if (showToast) showToast("Не удалось обновить журнал. На обработку это не влияет.");
    } catch {
      // A notification failure must not affect processing either.
    }
  }
  try {
    store = createHistoryStore({ onEvict });
    render = mountHistory(store, { onOpenResult, showToast });
    render();
  } catch {
    reportFailure();
  }

  function update(operation, args) {
    if (!store) {
      reportFailure();
      return false;
    }
    let changed;
    try {
      changed = store[operation](...args);
    } catch {
      reportFailure();
      return false;
    }
    try {
      if (render) render();
    } catch {
      reportFailure();
    }
    return changed;
  }
  return {
    start(...args) { return update("start", args); },
    complete(...args) { return update("complete", args); },
    fail(...args) { return update("fail", args); },
  };
}

function mountHistory(store, { onOpenResult, showToast }) {
  const section = document.querySelector('[data-page="history"]');
  const search = section.querySelector("#history-search");
  const filters = section.querySelector(".filters");
  const table = section.querySelector(".history-table");
  const heading = table.querySelector(".history-head");
  const titleRow = section.querySelector(".card-title-row");
  let filter = "all";
  let confirmingClear = false;

  search.placeholder = "Поиск по файлам и статусам...";
  search.setAttribute("aria-label", "Поиск по файлам и статусам журнала");
  const columns = heading.querySelectorAll("span");
  columns.forEach((column) => column.setAttribute("role", "columnheader"));
  columns[0].textContent = "Файлы задания";
  columns[1].textContent = "Время обработки";

  const filterValues = ["all", "completed", "processing", "failed"];
  const buttons = [...filters.querySelectorAll("button")];
  for (const [value, label] of [["cancelled", "Отменено"], ["interrupted", "Прервано / неизвестно"]]) {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = label;
    filters.append(button);
    buttons.push(button);
    filterValues.push(value);
  }
  const clear = document.createElement("button");
  clear.type = "button";
  clear.className = "text-button history-clear";
  const cancelClear = document.createElement("button");
  cancelClear.type = "button";
  cancelClear.className = "text-button history-clear";
  cancelClear.textContent = "Не очищать";
  titleRow.append(clear, cancelClear);

  const privacy = document.createElement("p");
  privacy.className = "muted history-privacy";
  privacy.textContent = "В данных приложения сохраняются имена локальных файлов, время и статус. Полные пути, ссылки и тексты не сохраняются в журнале. Очистка журнала не удаляет файлы результатов.";
  const storageStatus = document.createElement("p");
  storageStatus.className = "muted history-storage-status";
  storageStatus.setAttribute("role", "status");
  filters.after(privacy, storageStatus);

  const rows = document.createElement("div");
  rows.setAttribute("role", "rowgroup");
  table.replaceChildren(heading, rows);
  const empty = document.createElement("div");
  empty.className = "empty-state history-empty";
  empty.setAttribute("role", "status");
  table.after(empty);

  function cell(className) {
    const node = document.createElement("div");
    node.className = className;
    node.setAttribute("role", "cell");
    return node;
  }

  function render() {
    buttons.forEach((button, index) => {
      const selected = filterValues[index] === filter;
      button.classList.toggle("active", selected);
      button.setAttribute("aria-pressed", String(selected));
    });
    const busy = store.hasActive();
    if (busy) confirmingClear = false;
    clear.disabled = busy;
    clear.title = busy ? "Дождитесь окончания обработки" : "Очистить журнал, не удаляя файлы результатов";
    clear.textContent = confirmingClear ? "Подтвердить очистку" : "Очистить журнал";
    cancelClear.hidden = !confirmingClear;
    storageStatus.textContent = store.storageProblem();
    storageStatus.hidden = !storageStatus.textContent;

    const matches = store.entries({ filter, query: search.value });
    rows.replaceChildren(...matches.map((entry) => {
      const row = document.createElement("div");
      row.className = "history-row";
      row.setAttribute("role", "row");
      const names = cell("history-file");
      const label = document.createElement("strong");
      label.textContent = entry.files.join(", ");
      names.append(label);
      const result = store.result(entry.id);
      if (result && onOpenResult) {
        const open = document.createElement("button");
        open.className = "text-button history-open";
        open.type = "button";
        open.textContent = "Открыть результат";
        open.addEventListener("click", () => onOpenResult(result));
        names.append(open);
      } else if (entry.status === "completed") {
        const note = document.createElement("span");
        note.className = "history-row-note";
        note.textContent = "Результаты были сохранены в выбранную папку.";
        names.append(note);
      }
      const duration = cell("history-duration");
      duration.textContent = durationLabel(entry.durationMs);
      const status = cell("history-status");
      status.textContent = STATUS_LABELS[entry.status];
      if (["failed", "cancelled", "interrupted"].includes(entry.status)) {
        const note = document.createElement("span");
        note.className = "history-row-note";
        note.textContent = "Часть файлов могла быть сохранена. Проверьте папку результатов.";
        status.append(note);
      }
      const date = cell("history-date");
      date.textContent = dateFormatter.format(entry.startedAt);
      row.append(names, duration, status, date);
      return row;
    }));
    empty.hidden = matches.length > 0;
    empty.textContent = matches.length === 0 && store.entries().length
      ? "Поиск и фильтры не нашли записей."
      : "В журнале пока нет записей.";
  }

  buttons.forEach((button, index) => button.addEventListener("click", () => {
    filter = filterValues[index];
    render();
  }));
  search.addEventListener("input", render);
  clear.addEventListener("click", () => {
    if (!confirmingClear) {
      confirmingClear = true;
    } else if (store.clear()) {
      confirmingClear = false;
      if (showToast && !store.storageProblem()) showToast("Журнал очищен. Файлы результатов не удалены.");
    }
    render();
  });
  cancelClear.addEventListener("click", () => { confirmingClear = false; render(); });
  return render;
}
