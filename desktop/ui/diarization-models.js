export function setupDiarizationControls({ document, invoke }) {
  const toggle = document.querySelector("#asr-diarization");
  const select = document.querySelector("#asr-diarization-model");
  const status = document.querySelector("#asr-diarization-status");
  const retry = document.querySelector("#retry-diarization-models");
  const wespeakerHelp = document.querySelector("#asr-diarization-wespeaker-help");
  const communityHelp = document.querySelector("#asr-diarization-community-help");
  const options = new Map([...select.options].map((option) => [option.value, option]));
  let ready = false;

  function updateControls() {
    const community = select.value === "pyannote-community";
    select.disabled = !ready || !toggle.checked;
    wespeakerHelp.hidden = !ready || community;
    communityHelp.hidden = !ready || !community;
    select.setAttribute("aria-describedby", community ? communityHelp.id : wespeakerHelp.id);
  }

  async function refresh() {
    ready = false;
    toggle.disabled = true;
    retry.hidden = true;
    status.hidden = false;
    status.textContent = invoke
      ? "Проверка доступных моделей диаризации…"
      : "Диаризация доступна только в настольном приложении.";
    updateControls();
    if (!invoke) return;

    try {
      const available = await invoke("available_diarization_models");
      if (!available.length || available.some((id) => !options.has(id))) {
        throw new Error("Неизвестный или пустой список моделей диаризации");
      }
      select.replaceChildren(...available.map((id) => options.get(id)));
      select.value = available[0];
      ready = true;
      toggle.disabled = false;
      status.hidden = true;
      updateControls();
    } catch (error) {
      status.textContent = `Не удалось получить доступные модели диаризации: ${error}`;
      retry.hidden = false;
    }
  }

  toggle.addEventListener("change", updateControls);
  select.addEventListener("change", updateControls);
  retry.addEventListener("click", refresh);
  return { refresh };
}
