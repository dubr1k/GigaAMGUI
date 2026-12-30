import { tinyLanguages } from "./tiny-languages.js";

function setupLanguageSearch(document, prefix, onInput) {
  const select = document.querySelector(`#${prefix}-language`);
  if (!select) return;
  const search = document.createElement("input");
  search.type = "search";
  let installed = [];
  select.before(search);
  const render = () => {
    const english = document.documentElement.lang === "en";
    search.placeholder = english ? "Language name or code" : "Название или код языка";
    search.setAttribute("aria-label", search.placeholder);
    const query = search.value.toLowerCase().trim();
    const previous = select.value;
    const matches = tinyLanguages.filter(row => row.slice(0, 4).some(value => value.toLowerCase().includes(query)));
    const options = matches.map(([code, ru, native, en, mb]) => {
      const title = english ? en : ru;
      const extra = title.toLowerCase() === native.toLowerCase() ? "" : " · " + native;
      const hint = installed.includes(code) ? "✓" : `↓ ${mb} MB`;
      return new Option(`${title}${extra} · ${code} · ${hint}`, code);
    });
    select.replaceChildren(new Option("Auto · RU / EN / UK", "auto"), ...options);
    const auto = ["auto", "авто"].includes(query);
    const exact = matches.find(row => row[0] === query);
    select.value = !query ? previous : auto ? "auto" : (exact || matches[0])?.[0] || "auto";
    search.setCustomValidity(matches.length || auto ? "" : english ? "Language not found" : "Язык не найден");
  };
  search.addEventListener("input", () => { render(); onInput(); });
  select.addEventListener("change", () => { search.value = ""; render(); onInput(); });
  render();
  return (codes = installed) => { installed = codes; render(); };
}

export function setupModelSelectors({ document, invoke, showToast }) {
  const asr = document.querySelector("#asr-model");
  const live = document.querySelector("#live-model");
  const status = document.querySelector("#asr-model-cache-status");
  const languagePickers = ["asr", "live"].map(prefix => setupLanguageSearch(document, prefix, renderStatus));
  let models = null;
  let refreshId = 0;

  function renderLanguages() {
    for (const [prefix, model] of [["asr", asr], ["live", live]]) {
      const field = document.querySelector(`#${prefix}-language-field`);
      if (!field) continue;
      field.hidden = model.value !== "tinyasr-en-ru-uk";
      field.querySelector("select").disabled = field.hidden;
      field.querySelector("input").disabled = field.hidden;
    }
  }
  function renderStatus() {
    renderLanguages();
    const selected = models?.find(({ id }) => id === asr.value);
    const code = document.querySelector("#asr-language")?.value;
    const ready = selected?.id === "tinyasr-en-ru-uk" && code && code !== "auto"
      ? selected.installed_languages?.includes(code) : selected?.installed;
    status.textContent = selected
      ? ready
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
      const tiny = models.find(({ id }) => id === "tinyasr-en-ru-uk");
      languagePickers.forEach(render => render?.(tiny?.installed_languages || []));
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

  return { refresh, localize: () => languagePickers.forEach(render => render?.()) };
}
