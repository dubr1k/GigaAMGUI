export function setupModelSelectors({ document, invoke, showToast }) {
  const asr = document.querySelector("#asr-model");
  const live = document.querySelector("#live-model");
  const status = document.querySelector("#asr-model-cache-status");
  let models = null;
  let refreshId = 0;

  function renderLanguages() {
    for (const [prefix, model] of [["asr", asr], ["live", live]]) {
      const field = document.querySelector(`#${prefix}-language-field`);
      if (!field) continue;
      field.hidden = model.value !== "tinyasr-en-ru-uk";
      field.querySelector("select").disabled = field.hidden;
    }
  }
  function renderStatus() {
    renderLanguages();
    const selected = models?.find(({ id }) => id === asr.value);
    status.textContent = selected
      ? selected.installed
        ? "Файлы модели распознавания найдены на диске. Их проверка и загрузка в память могут занять время."
        : "Файлы модели распознавания найдены не полностью. При запуске может потребоваться интернет для скачивания."
      : "Не удалось определить наличие файлов модели распознавания.";
  }

  asr.addEventListener("change", renderStatus);
  live.addEventListener("change", renderLanguages);

  async function refresh() {
    const id = ++refreshId;
    if (!invoke) {
      renderStatus();
      return;
    }
    try {
      const available = await invoke("list_models");
      if (id !== refreshId) return;
      models = available;
      for (const select of [asr, live]) {
        const selected = select.value;
        select.replaceChildren(...models.map(({ id, label }) => {
          const option = document.createElement("option");
          option.value = id;
          option.textContent = label;
          return option;
        }));
        if (models.some(({ id }) => id === selected)) select.value = selected;
      }
      renderStatus();
      return models;
    } catch (error) {
      if (id !== refreshId) return;
      models = null;
      renderStatus();
      showToast(`Не удалось получить список моделей: ${error}`);
    }
  }

  return { refresh };
}
