import { setupReleaseNotes } from "./release-notes/notes.js";

const day = 24 * 60 * 60 * 1000;

export function setupUpdates({ document, invoke, settings, saveSettings, showToast, listen, copyText }) {
  const field = (name) => document.querySelector("#update-" + name);
  const mode = field("mode");
  const check = field("check");
  const action = field("action");
  const cancel = field("cancel");
  const skip = field("skip");
  const status = field("status");
  const showNotes = setupReleaseNotes(field("details"), field("notes"), {
    copyLink: (url) => copyText(url, document.documentElement.lang === "en" ? "Link copied" : "Ссылка скопирована"),
  });
  let offer = {};
  let working = false;
  mode.value = settings.updateMode || (settings.autoUpdates === false ? "manual" : "notify");

  function render(message = "") {
    const { current, supported, version, ready, scheduled, size } = offer;
    field("version").textContent = current ? "Установлена версия " + current : "";
    const skipped = version && version === settings.skippedUpdate;
    const available = version && !skipped;
    const details = ready ? "скачана и проверена" : (size / 1048576).toFixed(1) + " МБ";
    const summary = scheduled ? "Установка при выходе" : skipped ? "Пропущена версия" : "Доступна версия";
    status.textContent = message || (!supported ? "Обновление доступно в сборках для Windows и Linux AppImage."
      : version ? summary + " " + version + " · " + details
      : settings.updateCheck ? "Новых версий нет." : "Обновления загружаются с GitHub Releases.");
    showNotes(version && offer.notes);
    action.textContent = ready ? "Установить сейчас" : "Скачать";
    skip.textContent = skipped ? "Вернуть версию" : "Пропустить";
    action.hidden = !available;
    skip.hidden = !version;
    for (const control of [mode, check, action, skip]) control.disabled = working || !supported;
    cancel.hidden = true;
  }

  async function request(name) {
    if (name === "check") status.textContent = "Проверка GitHub Releases…";
    if (name === "download") {
      status.textContent = "Скачивание обновления…";
      cancel.hidden = false;
    }
    if (name === "install") status.textContent = "Проверка и запуск установки…";
    offer = await invoke("app_update", { action: name });
  }

  async function automatic() {
    if (!offer.version || offer.version === settings.skippedUpdate) return;
    if (["install", "download"].includes(mode.value) && !offer.ready) await request("download");
    if (offer.ready && !offer.scheduled && mode.value === "install") await request("schedule");
  }

  async function run(task, background = false) {
    if (working) return;
    working = true;
    render();
    let message = "";
    try {
      await task();
    } catch (error) {
      message = String(error);
      if (!background) showToast(message);
    } finally {
      working = false;
      render(message);
    }
  }

  async function checkNow(background) {
    await run(async () => {
      await request("check");
      settings.updateCheck = Date.now();
      saveSettings();
      await automatic();
      if (background && offer.version && settings.skippedUpdate !== offer.version) {
        showToast("Доступна версия " + offer.version + ". Откройте настройки обновлений.");
      }
    }, background);
  }

  async function due() {
    if (!offer.supported || mode.value === "manual") return;
    const elapsed = Date.now() - (settings.updateCheck || 0);
    if (elapsed < 0 || elapsed >= day) await checkNow(true);
  }

  mode.addEventListener("change", () => run(async () => {
    settings.updateMode = mode.value;
    saveSettings();
    if (mode.value !== "install" && offer.scheduled) await request("unschedule");
    if (mode.value === "install" && offer.ready) await automatic();
  }));
  check.addEventListener("click", () => checkNow(false));
  action.addEventListener("click", () => run(async () => {
    if (offer.ready) return request("install");
    await request("download");
    await automatic();
  }));
  cancel.addEventListener("click", () => invoke("cancel_update").catch((error) => showToast(String(error))));
  skip.addEventListener("click", () => run(async () => {
    if (offer.scheduled) await request("unschedule");
    settings.skippedUpdate = settings.skippedUpdate === offer.version ? "" : offer.version;
    saveSettings();
  }));

  async function start() {
    render();
    if (!invoke) return;
    await run(async () => {
      if (listen) {
        await listen("update-progress", ({ payload }) => {
          status.textContent = "Скачивание обновления · " + payload + "%";
        });
        await listen("update-error", ({ payload }) => {
          offer.scheduled = false;
          render(payload);
          showToast(payload);
        });
      }
      await request("status");
      if (offer.ready && mode.value === "install") await automatic();
    });
    await due();
  }

  return { start, due };
}
