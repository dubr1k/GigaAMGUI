import { setupReleaseNotes } from './release-notes/notes.js?v=20261227';

// Сетевые проверки и загрузка весов независимы. Вход сам по себе ничего не скачивает.
globalThis.gigaamMaintenance = (() => {
    const node = (id) => document.getElementById(id);
    const text = (ru, en) => document.documentElement.lang === 'en' ? en : ru;
    const auto = node('release-auto');
    const check = node('release-check');
    const link = node('release-link');
    const showNotes = setupReleaseNotes(node('release-details'), node('release-notes'), { browserLinks: true });
    const select = node('library-model');
    const download = node('library-download');
    const cancel = node('library-cancel');
    let active = false;
    let release = null;
    let listing = null;
    let job = {};
    let pollTimer;
    let polling = false;
    auto.checked = localStorage.getItem('gigaam_release_notify') === '1';

    async function request(path, method = 'GET') {
        const response = await fetch('/api/maintenance/' + path, { method, cache: 'no-store' });
        if (!response.ok) throw new Error(String(response.status));
        return response.json();
    }

    function renderRelease() {
        link.hidden = !release?.available;
        showNotes(release?.available && release.notes);
        node('maintenance-tab').classList.toggle('update-available', Boolean(release?.available));
        const status = node('release-status');
        if (!release) {
            status.textContent = text('Проверка через GitHub Releases.', 'Check via GitHub Releases.');
        } else if (release.failed) {
            status.textContent = text('Не удалось проверить релиз. Повторите позже.', 'Release check failed. Try again later.');
        } else if (release.available) {
            status.textContent = text('Доступно обновление ', 'Update available ') + release.current + ' → ' + release.latest;
            link.href = 'https://github.com/dubr1k/GigaAMGUI/releases/tag/v' + encodeURIComponent(release.latest);
        } else {
            status.textContent = text('Новых версий нет. Установлена ', 'Up to date. Installed ') + release.current;
        }
    }

    async function checkRelease() {
        if (!active || check.disabled) return;
        check.disabled = true;
        node('release-status').textContent = text('Проверяем GitHub…', 'Checking GitHub…');
        try {
            release = await request('release');
            localStorage.setItem('gigaam_release_seen', JSON.stringify({ ...release, time: Date.now() }));
        } catch {
            release = { failed: true };
        } finally {
            check.disabled = false;
            renderRelease();
        }
    }

    function due() {
        if (!active || !auto.checked) return;
        let cached;
        try { cached = JSON.parse(localStorage.getItem('gigaam_release_seen')); } catch { /* Нет кэша. */ }
        const elapsed = Date.now() - cached?.time;
        if (elapsed >= 0 && elapsed < 86400000) {
            release = cached;
            renderRelease();
        } else {
            void checkRelease();
        }
    }

    function renderModels() {
        const model = listing?.models.find((row) => row.id === select.value);
        const running = ['running', 'cancelling'].includes(job.state);
        const installed = ['local', 'bundled'].includes(model?.state);
        select.disabled = !model || running;
        download.disabled = !model || installed || running || listing?.offline || listing?.recovery;
        cancel.hidden = !running;
        cancel.disabled = job.state === 'cancelling';
        const status = node('library-state');
        if (running) {
            const count = job.total ? ' · ' + job.done + '/' + job.total : '';
            status.textContent = job.state === 'running'
                ? text('Скачивание и проверка файлов', 'Downloading and verifying files') + count
                : text('Отмена загрузки…', 'Cancelling download…');
        } else if (!model || job.state === 'unavailable') {
            status.textContent = text('Не удалось обновить список моделей.', 'Could not refresh the model list.');
        } else if (installed) {
            status.textContent = text('Уже на диске.', 'Already on disk.');
        } else if (listing.offline || listing.recovery) {
            status.textContent = text('Загрузки на сервере отключены.', 'Downloads are disabled on the server.');
        } else if (job.id === model.id && job.state === 'failed') {
            status.textContent = text('Ошибка загрузки. Проверьте доступ и свободное место.', 'Download failed. Check access and disk space.');
        } else if (job.id === model.id && job.state === 'cancelled') {
            status.textContent = text('Загрузка отменена.', 'Download cancelled.');
        } else {
            status.textContent = model.gated
                ? text('Нужны разрешение и HF Token на сервере.', 'Requires access approval and a server HF Token.')
                : text('Загрузка начнётся по кнопке.', 'Use the download button to start.');
        }
    }

    function renderList() {
        if (!listing) return;
        const previous = select.value;
        select.replaceChildren(...listing.models.map((row) => {
            const ready = ['local', 'bundled'].includes(row.state) ? '✓ ' : '';
            return new Option(ready + row.title + ' · ' + row.mb + text(' МБ', ' MB'), row.id);
        }));
        const selected = ['running', 'cancelling'].includes(job.state) ? job.id : previous;
        if (listing.models.some((m) => m.id === selected)) select.value = selected;
    }

    async function refresh(command = 'status') {
        if (polling || !active) return;
        clearTimeout(pollTimer);
        polling = download.disabled = cancel.disabled = true;
        try {
            if (command === 'start') {
                job = await request('models/' + encodeURIComponent(select.value), 'POST');
            } else {
                job = await request('download', command === 'cancel' ? 'DELETE' : 'GET');
            }
            if (!listing || command === 'reload' || !['running', 'cancelling'].includes(job.state)) {
                listing = await request('models');
                renderList();
            }
        } catch {
            job = { state: 'unavailable' };
        } finally {
            polling = false;
            renderModels();
            if (active && ['running', 'cancelling'].includes(job.state)) {
                pollTimer = setTimeout(() => refresh(), 1500);
            }
        }
    }

    check.addEventListener('click', checkRelease);
    auto.addEventListener('change', () => {
        localStorage.setItem('gigaam_release_notify', auto.checked ? '1' : '0');
        due();
    });
    select.addEventListener('change', renderModels);
    download.addEventListener('click', () => refresh('start'));
    cancel.addEventListener('click', () => refresh('cancel'));
    node('library-reload').addEventListener('click', () => refresh('reload'));
    node('maintenance-tab').addEventListener('click', () => refresh('reload'));
    setInterval(due, 3600000);
    return {
        session(loggedIn) {
            active = loggedIn;
            if (active) {
                due();
                if (node('tab-maintenance').classList.contains('active')) void refresh('reload');
            } else clearTimeout(pollTimer);
        },
        language() { renderRelease(); renderList(); renderModels(); },
    };
})();
