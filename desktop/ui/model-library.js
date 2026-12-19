import { logEntry } from "./processing-log.js";

export function setupModelLibrary({ document, invoke, refresh, showToast, listen, logs }) {
  const field = (name) => document.querySelector("#library-" + name);
  const select = field("select");
  const path = field("path");
  const choose = field("choose");
  const download = field("download");
  const cancel = field("cancel");
  const status = field("status");
  const reload = field("reload");
  let location;
  let models = [];
  let busy = false;
  let loading = false;

  function render(message = "") {
    const model = models.find(({ id }) => id === select.value);
    const tiny = model?.id === "tinyasr-en-ru-uk";
    path.textContent = (tiny && location?.shared) || location?.directory || "Папка не выбрана";
    select.disabled = busy || !model;
    download.disabled = busy || !model || model.installed;
    cancel.hidden = !loading;
    field("progress").hidden = !loading;
    reload.disabled = !invoke || busy;
    choose.disabled = !invoke || busy || location?.managed;
    const hint = location?.managed ? " Папка задана переменными окружения." : "";
    status.textContent = message || (!model ? "Список моделей недоступен."
      : (model.installed ? "Файлы модели на диске." : "Модель можно скачать перед работой.") + hint);
  }

  async function load(chooseFolder = false) {
    location = await invoke("model_storage", { choose: chooseFolder });
    const data = await refresh();
    if (!data) throw new Error("Не удалось обновить список моделей");
    models = [...data];
    if (location.community != null) {
      models.push({ id: "pyannote-community", label: "Community-1 · разделение спикеров", installed: location.community });
    }
    const selected = select.value;
    select.replaceChildren(...models.map(({ id, label, installed }) => {
      const option = document.createElement("option");
      option.value = id;
      option.textContent = label + (installed ? " · на диске" : "");
      return option;
    }));
    if (models.some(({ id }) => id === selected)) select.value = selected;
  }

  function updateProgress(payload) {
    if (!payload || payload.job_id !== "model-library") return;
    const entry = logEntry(payload, document.documentElement?.lang === "en");
    if (!entry) return;
    status.textContent = entry;
    const progress = field("progress");
    if (Number.isFinite(payload.percent)) {
      progress.max = 100;
      progress.value = Math.max(0, Math.min(100, payload.percent));
    } else if (typeof progress.removeAttribute === "function") {
      progress.removeAttribute("value");
    }
    logs?.update?.(payload);
  }

  async function run(chooseFolder = false, fetchModel = false) {
    if (busy || !invoke) return;
    busy = true;
    loading = fetchModel;
    render(fetchModel ? "Скачивание и проверка файлов…" : "Проверка каталога…");
    let message = "";
    let unlisten = null;
    try {
      if (fetchModel) {
        const progress = field("progress");
        if (typeof progress.removeAttribute === "function") progress.removeAttribute("value");
        logs?.start?.();
        if (typeof listen === "function") {
          const stop = await listen("transcription-progress", ({ payload }) => updateProgress(payload));
          unlisten = typeof stop === "function" ? stop : null;
        }
        await invoke("download_model", { model: select.value, directory: location.directory });
      }
      await load(chooseFolder);
    } catch (error) {
      message = String(error);
      showToast(message);
      if (fetchModel) {
        logs?.update({ stage: message === "Задание отменено" ? "cancelled" : "failed" });
        try { await load(); } catch { models = []; }
      }
    } finally {
      if (typeof unlisten === "function") unlisten();
      if (fetchModel) logs?.finish();
      loading = busy = false;
      render(message);
    }
  }

  select.addEventListener("change", () => render());
  choose.addEventListener("click", () => run(true));
  reload.addEventListener("click", () => run());
  download.addEventListener("click", () => run(false, true));
  cancel.addEventListener("click", () =>
    invoke("cancel_transcription", { jobId: "model-library" }).catch((error) => showToast(String(error))));
  render();
  return { refresh: () => run() };
}
