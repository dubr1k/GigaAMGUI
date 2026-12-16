export function setupModelLibrary({ document, invoke, refresh, showToast }) {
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

  async function run(chooseFolder = false, fetchModel = false) {
    if (busy || !invoke) return;
    busy = true;
    loading = fetchModel;
    render(fetchModel ? "Скачивание и проверка файлов…" : "Проверка каталога…");
    let message = "";
    try {
      if (fetchModel) await invoke("download_model", { model: select.value, directory: location.directory });
      await load(chooseFolder);
    } catch (error) {
      message = String(error);
      showToast(message);
      if (fetchModel) {
        try { await load(); } catch { models = []; }
      }
    } finally {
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
