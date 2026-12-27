// Один источник на сеанс просмотра. В localStorage попадает режим, но не файл и не текст.
globalThis.gigaamPlayer = (() => {
    const node = id => document.getElementById(id);
    const text = (ru, en) => document.documentElement.lang === 'en' ? en : ru;
    const reader = node('result-reader');
    const player = node('player');
    const video = node('player-video');
    const seek = node('player-seek');
    const editor = node('reader-text');
    const mirror = node('reader-mirror');
    const follow = node('reader-follow');
    const sources = new Map();
    const drafts = new Map();
    let result, timeline, media, mediaEvents, objectURL, exporting;
    let hasVideo = false;
    let activeCue = null;
    let frame, stopTimer, stopAt;
    let message = '';
    let clipStatus = '';
    let scrollFraction = 0;
    let lastSecond;

    function clock(seconds, precise = false) {
        const ms = Math.max(0, Math.round(seconds * 1000));
        const pad = n => String(n).padStart(2, '0');
        const hours = Math.floor(ms / 3600000);
        return (hours ? pad(hours) + ':' : '') + pad(Math.floor(ms / 60000) % 60) + ':' +
            pad(Math.floor(ms / 1000) % 60) + (precise ? '.' + String(ms % 1000).padStart(3, '0') : '');
    }

    function label(id, value) {
        const el = node(id);
        el.title = value;
        el.setAttribute('aria-label', value);
    }

    function renderStatus() {
        const status = node('reader-status');
        status.classList.toggle('error', ['unsupported', 'blocked', 'window'].includes(message));
        status.textContent = {
            link: text('Для воспроизведения откройте исходную запись с устройства. Файл останется в браузере.',
                'Open the original recording on this device to play it. The file stays in your browser.'),
            loading: t('loading'),
            unsupported: text('Браузер не смог открыть запись. Выберите другой файл или аудиодорожку.',
                'This browser could not play the recording. Try another file or its audio track.'),
            blocked: text('Не удалось начать воспроизведение. Нажмите кнопку плеера.', 'Could not start playback. Press Play to retry.'),
            window: text('Этот режим просмотра недоступен в браузере.', 'This browser cannot open that view.'),
            untimed: text('В этом результате нет таймкодов. Запись можно слушать отдельно.',
                'There are no timestamps in this result. You can still play the recording.'),
            audio: text('Видео недоступно. Воспроизводится аудиодорожка.', 'Video unavailable. Playing the audio track.'),
        }[message] || '';
        node('reader-link').textContent = t(media ? 'changeSource' : 'linkSource');
        node('reader-link').toggleAttribute('data-link', !media);
        node('reader-link').title = result ? sources.get(result.task_id)?.name || '' : '';
    }

    function renderButtons() {
        const paused = !media || media.paused;
        const muted = media?.muted || media?.volume === 0;
        label('player-toggle', paused ? text('Воспроизвести', 'Play') : text('Пауза', 'Pause'));
        const shape = paused ? 'M7 4v16l13-8z' : 'M6 4h4v16H6zM14 4h4v16h-4z';
        node('player-toggle').querySelector('path').setAttribute('d', shape);
        node('player-mute').setAttribute('aria-pressed', String(muted));
        label('player-mute', muted ? text('Включить звук', 'Unmute') : text('Выключить звук', 'Mute'));
        label('video-pip', inPip() ? text('Вернуть видео', 'Return video') : text('Картинка в картинке', 'Picture-in-picture'));
        label('video-fullscreen', document.fullscreenElement === player ? text('Выйти из полноэкранного режима', 'Exit fullscreen')
            : text('На весь экран', 'Fullscreen'));
    }

    function language() {
        if (!result) return;
        label('player', text('Проигрыватель', 'Player'));
        label('video-size', text('Размер видео', 'Video size'));
        label('player-volume', text('Громкость', 'Volume'));
        label('player-rate', text('Скорость', 'Speed'));
        label('player-seek', text('Позиция', 'Position'));
        label('reader-text', t('transcript'));
        label('reader-edit', text('Править текст без перехода по записи', 'Edit without seeking'));
        label('reader-save', t('saveText'));
        editor.title = text('Нажмите на слово для перехода. Чтобы править без перемотки, включите карандаш.',
            'Click a word to play it. Turn on the pencil to edit without seeking.');
        editor.placeholder = t('noData');
        renderStatus();
        renderButtons();
        selectionChanged();
    }

    // Нативный редактор сохраняет курсор, выделение и историю отмены. Подсветка
    // рисуется на отдельном слое: смена слова никогда не меняет selection textarea.
    function syncMirror() {
        mirror.style.width = editor.clientWidth + 'px';
        mirror.style.transform = `translateY(${-editor.scrollTop}px)`;
    }

    function highlight(cue, scroll = true) {
        if (activeCue === cue) return;
        activeCue = cue;
        if (!cue) {
            if (CSS.highlights) CSS.highlights.delete('playing-word');
            else mirror.textContent = editor.value;
            return;
        }
        const range = document.createRange();
        if (CSS.highlights) {
            range.setStart(mirror.firstChild, cue.from);
            range.setEnd(mirror.firstChild, cue.to);
            CSS.highlights.set('playing-word', new Highlight(range));
        } else {
            const mark = document.createElement('mark');
            mark.textContent = timeline.text.slice(cue.from, cue.to);
            mirror.replaceChildren(timeline.text.slice(0, cue.from), mark, timeline.text.slice(cue.to));
            range.selectNodeContents(mark);
        }
        if (!scroll || !follow.checked) return;
        const word = range.getBoundingClientRect();
        const box = editor.getBoundingClientRect();
        if (word.top < box.top + 6 || word.bottom > box.bottom - 6) {
            editor.scrollTop += word.top - box.top - box.height * 0.35;
            syncMirror();
        }
    }

    function duration() {
        // У некоторых WebM длительность становится известна только в ходе воспроизведения.
        return Number.isFinite(media.duration) ? media.duration : (result.media_duration || 0);
    }

    function interval() {
        return !player.hidden && timeline.interval(editor.selectionStart, editor.selectionEnd, duration() || Infinity);
    }

    function selectionChanged() {
        if (!result) return;
        const span = interval();
        const long = span && span.end - span.start > result.max_clip_ms;
        if (CSS.highlights) {
            CSS.highlights.delete('selected-words');
            if (editor.selectionStart < editor.selectionEnd) {
                const range = document.createRange();
                range.setStart(mirror.firstChild, editor.selectionStart);
                range.setEnd(mirror.firstChild, editor.selectionEnd);
                CSS.highlights.set('selected-words', new Highlight(range));
            }
        }
        const clip = node('reader-clip');
        node('reader-selection').hidden = player.hidden || !timeline.cues.length;
        const edit = node('reader-edit');
        edit.hidden = node('reader-follow-label').hidden = player.hidden || !timeline.cues.length;
        // На телефоне касание слова не должно закрывать плеер экранной клавиатурой.
        const inputMode = edit.hidden || edit.getAttribute('aria-pressed') === 'true' ? 'text' : 'none';
        if (editor.inputMode !== inputMode) editor.inputMode = inputMode;
        node('reader-interval').textContent = span ? `${clock(span.start / 1000, true)} – ${clock(span.end / 1000, true)}`
            : text('Выделите текст', 'Select text');
        node('reader-play').disabled = !span;
        clip.hidden = !hasVideo;
        clip.disabled = !exporting && (!span || long);
        clip.textContent = t(exporting ? 'cancelClip' : 'saveClip');
        const status = node('reader-export');
        status.classList.toggle('error', Boolean(clipStatus && clipStatus !== 'busy'));
        const minutes = result.max_clip_ms / 60000;
        status.textContent = {
            busy: text('Сервер готовит фрагмент…', 'Preparing the clip on the server…'),
            failed: text('Не удалось сохранить MP4. Проверьте формат записи и доступ к серверу.',
                'Cannot save MP4. Check the recording format and server connection.'),
            401: text('Войдите заново, чтобы сохранить фрагмент.', 'Sign in again to export a clip.'),
            413: text('Слишком большой файл или фрагмент.', 'The file or clip is too large.'),
            429: text('Сервер уже сохраняет фрагмент. Повторите позже.', 'The server is already exporting a clip. Try later.'),
            504: text('Экспорт занял слишком много времени. Выделите более короткий отрывок.', 'Export timed out. Select a shorter passage.'),
        }[clipStatus] || (long && hasVideo ? text(`Для MP4 выделите не больше ${minutes} мин.`, `For MP4 select up to ${minutes} min.`) : '');
    }

    function inPip() {
        return document.pictureInPictureElement === video || video.webkitPresentationMode === 'picture-in-picture';
    }

    function leavePip() {
        if (document.pictureInPictureElement === video) return document.exitPictureInPicture();
        if (video.webkitPresentationMode === 'picture-in-picture') video.webkitSetPresentationMode('inline');
    }

    function sizeVideo() {
        const scale = Number(node('video-size').value);
        const grid = node('reader-grid');
        grid.style.setProperty('--player-width', (35 + scale * 0.24) + '%');
        grid.style.setProperty('--player-height', (14 + scale * 0.28) + 'vh');
    }

    function setMode(show) {
        if (!show && inPip()) leavePip();
        // При переносе строк меняется число пикселей. Возвращаемся в ту же
        // часть текста, даже если в широком виде он целиком поместился в поле.
        const overflow = editor.scrollHeight - editor.clientHeight;
        if (overflow > 0) scrollFraction = editor.scrollTop / overflow;
        node('reader-grid').classList.toggle('with-video', show);
        node('player-display').hidden = !hasVideo;
        node('video-frame').hidden = node('video-tools').hidden = !show;
        node('mode-video').setAttribute('aria-pressed', String(show));
        node('mode-audio').setAttribute('aria-pressed', String(!show));
        editor.scrollTop = Math.round(scrollFraction * (editor.scrollHeight - editor.clientHeight));
        syncMirror();
    }

    function clearStop() {
        clearTimeout(stopTimer);
        stopAt = null;
    }

    function updateClock() {
        if (!media || player.hidden) return;
        if (stopAt != null && media.currentTime >= stopAt) {
            media.pause();
            media.currentTime = stopAt;
            clearStop();
        }
        const time = media.currentTime;
        seek.value = time;
        if (lastSecond !== Math.floor(time)) {
            lastSecond = Math.floor(time);
            const end = duration();
            const stamp = clock(lastSecond) + ' / ' + (end ? clock(end) : '–:–');
            node('player-clock').textContent = stamp;
            seek.setAttribute('aria-valuetext', stamp);
        }
        highlight(timeline.atTime(time));
    }

    function tick() {
        updateClock();
        if (media && !media.paused) frame = requestAnimationFrame(tick);
    }

    function armStop() {
        clearTimeout(stopTimer);
        if (stopAt == null || media.paused) return;
        const remaining = (stopAt - media.currentTime) * 1000 / media.playbackRate;
        stopTimer = setTimeout(() => { updateClock(); armStop(); }, Math.max(12, remaining));
    }

    async function play() {
        const target = media;
        try {
            await target.play();
        } catch (error) {
            if (media !== target || error.name === 'AbortError') return;
            message = 'blocked';
            renderStatus();
        }
    }

    function jump(seconds, until = null) {
        clearStop();
        media.currentTime = Math.max(0, Math.min(seconds, duration() || Infinity));
        stopAt = until;
        updateClock();
        if (media.paused) play();
        else armStop();
    }

    function togglePlayback() {
        if (media.paused) play();
        else media.pause();
    }

    function detach() {
        exporting?.abort();
        exporting = null;
        clipStatus = '';
        clearStop();
        cancelAnimationFrame(frame);
        mediaEvents?.abort();
        if (inPip()) leavePip();
        if (document.fullscreenElement === player) document.exitFullscreen();
        if (media) {
            media.pause();
            media.removeAttribute('src');
            media.load();
            media = null;
        }
        if (objectURL) URL.revokeObjectURL(objectURL);
        objectURL = null;
        player.hidden = true;
        hasVideo = false;
        setMode(false);
        highlight(null);
    }

    function attach(file, audioFallback = false) {
        detach();
        media = audioFallback ? node('player-audio') : video;
        mediaEvents = new AbortController();
        const on = (event, fn) => media.addEventListener(event, fn, { signal: mediaEvents.signal });
        message = 'loading';
        renderStatus();
        selectionChanged();
        function updateDuration() {
            lastSecond = null;
            const end = duration();
            seek.disabled = end <= 0;
            seek.max = end || 1;
            selectionChanged();
            updateClock();
        }
        on('durationchange', updateDuration);
        on('loadedmetadata', () => {
            // Не смотрим на расширение: у MP4 может быть только звук, у MP3 — обложка.
            hasVideo = media === video && video.videoWidth > 0 && video.videoHeight > 0 &&
                (!video.videoTracks || video.videoTracks.length > 0);
            player.hidden = false;
            media.playbackRate = Number(node('player-rate').value);
            media.volume = Number(node('player-volume').value);
            setMode(hasVideo && localStorage.getItem('gigaam_video_mode') !== 'audio');
            node('video-pip').hidden = !(document.pictureInPictureEnabled && video.requestPictureInPicture) &&
                !video.webkitSupportsPresentationMode?.('picture-in-picture');
            node('video-fullscreen').hidden = !(document.fullscreenEnabled && player.requestFullscreen) && !video.webkitEnterFullscreen;
            message = audioFallback ? 'audio' : (timeline.cues.length ? '' : 'untimed');
            renderStatus();
            renderButtons();
            updateDuration();
            const rect = reader.getBoundingClientRect();
            if (rect.top > 0 && rect.bottom > innerHeight) reader.scrollIntoView({ block: 'start' });
        });
        on('error', () => {
            if (!audioFallback) {
                attach(file, true);
                return;
            }
            detach();
            sources.delete(result.task_id);
            message = 'unsupported';
            renderStatus();
            selectionChanged();
        });
        on('play', () => {
            if (message === 'blocked') { message = ''; renderStatus(); }
            renderButtons();
            cancelAnimationFrame(frame);
            tick();
            armStop();
        });
        on('pause', () => {
            cancelAnimationFrame(frame);
            clearTimeout(stopTimer);
            renderButtons();
            updateClock();
        });
        on('volumechange', renderButtons);
        on('ratechange', armStop);
        on('seeked', updateClock);
        on('timeupdate', updateClock);
        objectURL = URL.createObjectURL(file);
        media.src = objectURL;
    }

    function download(blob, suffix) {
        const link = document.createElement('a');
        link.download = result.filename.replace(/\.[^.]+$/, '') + suffix;
        link.href = URL.createObjectURL(blob);
        link.click();
        setTimeout(() => URL.revokeObjectURL(link.href), 1000);
    }

    async function exportClip() {
        if (exporting) { exporting.abort(); return; }
        const range = interval();
        const file = sources.get(result.task_id);
        if (!hasVideo || !range || !file) return;
        const info = `${file.name} (${formatSize(file.size)})\n${node('reader-interval').textContent}\n\n`;
        if (!confirm(info + text('Отправить весь файл на сервер для создания MP4? Сервер удалит копию записи и фрагмент после передачи. Повторного распознавания не будет.',
            'Send the entire file to the server to create an MP4? The server deletes the copy and the clip after transfer. No new transcription.'))) return;
        const request = new AbortController();
        exporting = request;
        clipStatus = 'busy';
        selectionChanged();
        try {
            const path = `/api/tasks/${encodeURIComponent(result.task_id)}/clip?start_ms=${range.start}&end_ms=${range.end}`;
            const response = await fetch(path, {
                method: 'POST', mode: 'same-origin', redirect: 'error', body: file,
                headers: { 'Content-Type': 'application/octet-stream' }, signal: request.signal,
            });
            if (exporting !== request) return;
            if (!response.ok) {
                clipStatus = [401, 413, 429, 504].includes(response.status) ? response.status : 'failed';
                return;
            }
            const clip = await response.blob();
            if (request.signal.aborted) return;
            download(clip, `-clip-${range.start}-${range.end}.mp4`);
            clipStatus = '';
        } catch {
            if (exporting === request) clipStatus = request.signal.aborted ? '' : 'failed';
        } finally {
            if (exporting === request) {
                exporting = null;
                selectionChanged();
            }
        }
    }

    function close() {
        if (!result) return;
        if (timeline.dirty) {
            drafts.set(result.task_id, { timeline, from: editor.selectionStart, to: editor.selectionEnd, scroll: editor.scrollTop });
        }
        detach();
        result = timeline = null;
        reader.hidden = true;
        CSS.highlights?.delete('selected-words');
        scrollFraction = 0;
        editor.value = mirror.textContent = node('reader-filename').textContent = '';
        node('reader-files').replaceChildren();
        node('reader-link').title = '';
    }

    function open(data) {
        close();
        result = data;
        const draft = drafts.get(data.task_id);
        const plain = data.result_files.find(file => file.format === 'txt') || data.result_files[0];
        timeline = draft?.timeline || new ResultTimeline(data.segments, plain?.content || '');
        reader.hidden = false;
        node('reader-filename').textContent = data.filename;
        node('reader-dirty').hidden = !timeline.dirty;
        node('reader-edit').setAttribute('aria-pressed', 'false');
        node('reader-save').hidden = !timeline.dirty;
        node('reader-originals').hidden = !data.result_files.length;
        node('reader-originals').open = false;
        for (const file of data.result_files) {
            const link = document.createElement('a');
            link.href = `/api/tasks/${encodeURIComponent(data.task_id)}/download?format=${encodeURIComponent(file.format)}`;
            link.textContent = link.download = file.name;
            const body = document.createElement('pre');
            body.className = 'result-text-preview';
            body.textContent = file.content;
            node('reader-files').append(link, body);
        }
        editor.value = mirror.textContent = timeline.text;
        editor.setSelectionRange(draft?.from || 0, draft?.to || 0);
        editor.scrollTop = draft?.scroll || 0;
        syncMirror();
        const file = sources.get(data.task_id);
        if (file) attach(file);
        else message = 'link';
        language();
        if (reader.getBoundingClientRect().top < 0) reader.scrollIntoView({ block: 'start' });
    }

    function forget(taskId) {
        if (result?.task_id === taskId) close();
        drafts.delete(taskId);
        sources.delete(taskId);
    }

    function reset() {
        close();
        drafts.clear();
        sources.clear();
    }

    node('reader-back').onclick = () => {
        const taskId = result.task_id;
        close();
        document.getElementById(`result-preview-${taskId}`)?.parentElement.querySelector('.result-view-btn')?.focus();
    };
    node('reader-link').onclick = () => node('reader-file').click();
    node('reader-file').onchange = e => {
        const file = e.target.files[0];
        e.target.value = '';
        if (!file || !result) return;
        if ((file.name !== result.filename || (result.file_size && result.file_size !== file.size)) &&
            !confirm(text('Имя или размер записи отличается. Таймкоды могут не совпасть. Открыть файл?',
                'The recording name or size differs. Timestamps may not match. Open it anyway?'))) return;
        sources.set(result.task_id, file);
        attach(file);
    };
    for (const mode of ['video', 'audio']) {
        node(`mode-${mode}`).onclick = () => {
            setMode(mode === 'video');
            localStorage.setItem('gigaam_video_mode', mode);
        };
    }
    node('video-size').oninput = sizeVideo;
    sizeVideo();
    node('video-fullscreen').onclick = async () => {
        try {
            if (document.fullscreenElement === player) await document.exitFullscreen();
            else if (document.fullscreenEnabled && player.requestFullscreen) await player.requestFullscreen();
            else video.webkitEnterFullscreen();
        } catch { message = 'window'; renderStatus(); }
    };
    node('video-pip').onclick = async () => {
        try {
            if (inPip()) await leavePip();
            else if (document.pictureInPictureEnabled && video.requestPictureInPicture) await video.requestPictureInPicture();
            else video.webkitSetPresentationMode('picture-in-picture');
        } catch { message = 'window'; renderStatus(); }
    };
    document.addEventListener('fullscreenchange', renderButtons);
    video.addEventListener('enterpictureinpicture', renderButtons);
    video.addEventListener('leavepictureinpicture', renderButtons);
    video.addEventListener('webkitpresentationmodechanged', renderButtons);
    video.onclick = node('player-toggle').onclick = togglePlayback;
    node('player-mute').onclick = () => {
        if (media.volume === 0) {
            node('player-volume').value = media.volume = 1;
            media.muted = false;
        } else media.muted = !media.muted;
    };
    node('player-volume').oninput = e => { media.muted = false; media.volume = Number(e.target.value); };
    node('player-rate').onchange = e => { media.playbackRate = Number(e.target.value); };
    seek.oninput = () => {
        clearStop();
        media.currentTime = Number(seek.value);
        updateClock();
    };
    seek.onkeydown = event => {
        if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
        event.preventDefault();
        seek.value = media.currentTime + (event.key === 'ArrowLeft' ? -5 : 5);
        seek.oninput();
    };
    node('reader-edit').onclick = () => {
        const button = node('reader-edit');
        const editing = button.getAttribute('aria-pressed') !== 'true';
        button.setAttribute('aria-pressed', String(editing));
        selectionChanged();
        editor.blur();
        if (editing) {
            media.pause();
            editor.focus({ preventScroll: true });
        }
    };
    editor.onscroll = syncMirror;
    new ResizeObserver(syncMirror).observe(editor);
    editor.onclick = event => {
        if (player.hidden || editor.selectionStart !== editor.selectionEnd || event.altKey || event.shiftKey ||
            node('reader-edit').getAttribute('aria-pressed') === 'true') return;
        const cue = timeline.atCaret(editor.selectionStart);
        if (cue) jump(cue.start);
    };
    editor.oninput = () => {
        media?.pause();
        clearStop();
        if (editor.value === timeline.original) {
            // Отмена правки возвращает таймкоды даже после удаления целой реплики.
            timeline = new ResultTimeline(result.segments, timeline.original);
            drafts.delete(result.task_id);
        } else timeline.edit(editor.value);
        highlight(null);
        mirror.textContent = timeline.text;
        syncMirror();
        if (media) highlight(timeline.atTime(media.currentTime), false);
        node('reader-dirty').hidden = node('reader-save').hidden = !timeline.dirty;
        selectionChanged();
    };
    editor.addEventListener('select', selectionChanged);
    editor.addEventListener('selectionchange', selectionChanged);
    editor.addEventListener('keyup', selectionChanged);
    follow.onchange = () => {
        if (follow.checked) { highlight(null); updateClock(); }
    };
    node('reader-play').onclick = () => {
        const span = interval();
        if (span) jump(span.start / 1000, span.end / 1000);
    };
    node('reader-save').onclick = () => download(new Blob([editor.value], { type: 'text/plain;charset=utf-8' }), '-edited.txt');
    node('reader-clip').onclick = exportClip;
    reader.addEventListener('mousedown', e => {
        if (e.target.closest('button') && document.activeElement === editor) e.preventDefault();
    });
    window.addEventListener('pagehide', reset);
    return {
        open, close, forget, reset, language,
        remember(tasks, files) {
            tasks.forEach((task, index) => sources.set(task.task_id, files[index]));
        },
        sync(tasks) {
            const ids = new Set(tasks.filter(task => task.status !== 'failed').map(task => task.task_id));
            if (result && !ids.has(result.task_id)) forget(result.task_id);
            for (const id of sources.keys()) if (!ids.has(id)) sources.delete(id);
            for (const id of drafts.keys()) if (!ids.has(id)) drafts.delete(id);
        },
    };
})();
