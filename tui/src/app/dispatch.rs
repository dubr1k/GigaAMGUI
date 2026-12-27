//! Actions from keys and clicks, and the decisions shared with them.

use std::{collections::HashSet, path::Path};

use serde_json::{json, Value};

use crate::{
    action::{Action, AreaId, ButtonId},
    commands::{
        accept_command_suggestion, apply_command_menu, clear_queue, command_menu_options,
        command_suggestions, is_command, open_command_menu, remove_selected_file, short_name,
        toggle_pets,
    },
    i18n::{t, tf, tn, Lang},
    lifecycle::{Activity, ConnectionState, JobKind},
    options::LLM_MODES,
    queue::RunSelection,
    requests::{
        get_timeline_payload, live_start_payload, live_stop_payload, llm_start_payload,
        playback_pause_payload, playback_play_payload, playback_stop_payload,
    },
    results::TranscriptReader,
    setting::Setting,
    settings_page::rows as setting_rows,
};

use super::{App, FileState, Focus, Page};

/// «вкл» / «выкл» (or `on` / `off`) for the status messages of the toggles.
pub(crate) fn on_off(lang: Lang, value: bool) -> &'static str {
    t(lang, if value { "value.on" } else { "value.off" })
}

pub(crate) fn llm_input_files(app: &App) -> Vec<String> {
    let mut seen = HashSet::new();
    app.result_files
        .iter()
        .chain(app.llm_extra_files.iter())
        .filter(|path| {
            matches!(
                Path::new(path).extension().and_then(|value| value.to_str()),
                Some("txt" | "md" | "srt" | "vtt")
            )
        })
        .filter(|path| seen.insert((*path).clone()))
        .cloned()
        .collect()
}

pub(crate) fn llm_can_run(app: &App) -> bool {
    !app.worker_down()
        && !app.running()
        && !llm_input_files(app).is_empty()
        && !app.llm_modes.is_empty()
        && (!app.llm_modes.iter().any(|mode| mode == "custom") || !app.llm_prompt.is_empty())
}

pub(crate) fn request_llm(app: &mut App) -> Vec<Value> {
    if app.worker_down() || app.running() {
        return Vec::new();
    }
    if llm_input_files(app).is_empty() {
        app.status = t(app.lang, "llm.inputs_empty").into();
    } else if app.llm_modes.is_empty() {
        app.status = t(app.lang, "status.llm_no_mode").into();
    } else if app.llm_modes.iter().any(|mode| mode == "custom") && app.llm_prompt.is_empty() {
        app.status = t(app.lang, "status.llm_no_prompt").into();
    } else {
        app.activity.start(JobKind::Llm);
        app.cancelled = false;
        app.status = tf(
            app.lang,
            "status.llm_starting",
            &[(
                "transcripts",
                &tn(app.lang, llm_input_files(app).len(), "plural.transcripts"),
            )],
        );
        return vec![llm_start_payload(app)];
    }
    Vec::new()
}

/// First Esc requests cooperative cancellation; later presses open confirmation.
pub(crate) fn esc_should_soft_cancel(app: &App) -> bool {
    app.llm_running() && !app.activity.is_stopping()
}

/// Help/path overlays consume Esc before cancellation or force-stop confirmation.
pub(crate) fn esc_is_cancel(app: &App) -> bool {
    app.running()
        && !app.help_open
        && !app.show_path
        && !app.stop_confirmation
        && !esc_should_soft_cancel(app)
}

/// The one-line hint under the main area, as an i18n key. The first matching
/// situation wins: a dead worker outranks everything, then the two kinds of run,
/// then the furthest stage the session has reached.
pub(crate) fn next_step(app: &App) -> &'static str {
    if app.connection.state == ConnectionState::Connecting {
        "hint.worker_connecting"
    } else if app.worker_down() {
        "hint.worker_down"
    } else if app.live_running() {
        "hint.stop_live"
    } else if app.llm_running() {
        "hint.cancel_llm"
    } else if !app.pending_inputs.is_empty() {
        "hint.adding_inputs"
    } else if app.activity == Activity::Starting(JobKind::Asr) {
        "hint.batch_starting"
    } else if app.running() {
        "hint.cancel_batch"
    } else if app.can_start(RunSelection::Pending) {
        "hint.start"
    } else if !app.llm_results.is_empty() {
        "hint.view_result"
    } else if !app.result_files.is_empty() {
        "hint.run_llm"
    } else if !app.queue.items.is_empty() {
        "hint.queue_actions"
    } else {
        "hint.add_files"
    }
}

/// After the worker is killed and respawned nothing it was doing survives, so every
/// "in flight" flag and buffer of both the transcription and the LLM run must go back to
/// idle; the fresh worker will never send the `completed`/`llm_completed` that would.
pub(crate) fn reset_after_worker_restart(app: &mut App) {
    app.batch = None;
    app.rerun_confirmation = None;
    app.failed_inputs
        .extend(app.pending_inputs.drain(..).map(|r| r.original));
    app.outbox.clear();
    for item in &mut app.queue.items {
        if item.state == FileState::Processing {
            item.state = FileState::Cancelled;
        }
    }
    app.activity = Activity::Idle;
    app.cancelled = true;
    app.llm_stream.clear();
    if let Some(reader) = &mut app.reader {
        reader.playback.playing = false;
        reader.playback.paused = false;
        reader.loading = false;
    }
    app.live.state = "idle".into();
    app.live.partial = None;
}

/// The one place where an action changes state, whether it came from a key or a click.
/// Returns the commands the caller must send to the worker; `dispatch` itself never
/// writes to the process, so the tests need no worker and `main` keeps the only
/// handle that can respawn it.
pub(crate) fn dispatch(app: &mut App, action: Action) -> Vec<Value> {
    if app.stop_confirmation && !matches!(action, Action::ConfirmStop(_)) {
        return Vec::new();
    }
    if app.rerun_confirmation.is_some() && !matches!(action, Action::ConfirmRerun(_)) {
        return Vec::new();
    }
    if app.reader.is_some() {
        if !matches!(
            action,
            Action::CloseReader
                | Action::ReaderNext
                | Action::ReaderPrev
                | Action::ReaderPlay
                | Action::ReaderTogglePause
                | Action::ReaderSelect { .. }
                | Action::OpenResult(_)
                | Action::Scroll(AreaId::Reader, _)
        ) {
            return Vec::new();
        }
    } else if app.live.open {
        if !matches!(
            action,
            Action::StopLive
                | Action::CloseLive
                | Action::StartLive
                | Action::Scroll(AreaId::Live, _)
        ) {
            return Vec::new();
        }
    } else if app.results_open
        && !matches!(
            action,
            Action::ShowResults(_)
                | Action::SelectResult(_)
                | Action::OpenResult(_)
                | Action::OpenReader
                | Action::Scroll(AreaId::Results | AreaId::ResultPath, _)
        )
    {
        return Vec::new();
    }
    // During a run the queue is read-only; selection and inspection stay available.
    let edits_idle_state = matches!(
        action,
        Action::RemoveFile(_)
            | Action::UndoRemove
            | Action::AddFiles
            | Action::RetryInputs
            | Action::OpenMenu(_)
            | Action::MenuItem(_)
            | Action::Suggestion(_)
            | Action::ToggleMode(_)
            | Action::RemoveLlmInput(_)
            | Action::EditCommand(_)
            | Action::SettingsRow(_)
            | Action::ToggleSetting(_)
    );
    if edits_idle_state && app.running() {
        return Vec::new();
    }
    match action {
        Action::ShowResults(show) => {
            app.results_open = show;
            app.result_cursor = app
                .result_cursor
                .min(app.saved_results().len().saturating_sub(1));
            if show {
                app.result_notice.clear();
            }
        }
        Action::SelectResult(index) => {
            app.result_cursor = index.min(app.saved_results().len().saturating_sub(1));
            app.scroll.insert(AreaId::ResultPath, 0);
        }
        Action::OpenResult(folder) => app.open_selected_result(folder),
        Action::OpenReader => {
            let Some(path) = app.saved_results().get(app.result_cursor).cloned() else {
                return Vec::new();
            };
            if !Path::new(&path).is_file() {
                let error = format!("{path}: not a regular file");
                app.result_notice = tf(app.lang, "results.open_error", &[("error", &error)]);
                app.status = app.result_notice.clone();
                app.log(app.status.clone());
                return Vec::new();
            }
            let file_index = app.result_file_indices.get(&path).copied();
            let supports_timeline = app.connection.has_capability("timeline_chunks_v1");
            let request_timeline = supports_timeline && file_index.is_some();
            app.reader = Some(TranscriptReader::open(path, file_index, request_timeline));
            app.scroll.insert(AreaId::Reader, 0);
            if request_timeline {
                if let Some(idx) = file_index {
                    return vec![get_timeline_payload(idx)];
                }
            }
        }
        Action::CloseReader => {
            let stop_audio = app
                .reader
                .as_ref()
                .is_some_and(|r| r.playback.playing || r.playback.paused);
            app.reader = None;
            if stop_audio && app.connection.has_capability("playback_v1") {
                return vec![playback_stop_payload()];
            }
        }
        Action::ReaderNext => {
            if let Some(reader) = &mut app.reader {
                reader.next_target();
            }
        }
        Action::ReaderPrev => {
            if let Some(reader) = &mut app.reader {
                reader.prev_target();
            }
        }
        Action::ReaderSelect { seg_idx, word_idx } => {
            if let Some(reader) = &mut app.reader {
                reader.select_target(seg_idx, word_idx);
            }
            return dispatch(app, Action::ReaderPlay);
        }
        Action::ReaderPlay => {
            let Some(reader) = &mut app.reader else {
                return Vec::new();
            };
            if !app.connection.has_capability("playback_v1") {
                reader.notice = t(app.lang, "reader.playback_unsupported").into();
                app.status = reader.notice.clone();
                return Vec::new();
            }
            let Some(file_index) = reader.file_index else {
                reader.notice = t(app.lang, "reader.audio_unavailable").into();
                app.status = reader.notice.clone();
                return Vec::new();
            };
            let start_ms = reader.selected_start_ms().unwrap_or(0);
            reader.playback.playing = true;
            reader.playback.paused = false;
            reader.playback.position_ms = start_ms;
            reader.playback.file_index = Some(file_index);
            reader.playback.error = None;
            reader.notice.clear();
            return vec![playback_play_payload(file_index, start_ms)];
        }
        Action::ReaderTogglePause => {
            let Some(reader) = &mut app.reader else {
                return Vec::new();
            };
            if !app.connection.has_capability("playback_v1") {
                reader.notice = t(app.lang, "reader.playback_unsupported").into();
                app.status = reader.notice.clone();
                return Vec::new();
            }
            if reader.playback.playing {
                reader.playback.playing = false;
                reader.playback.paused = true;
                return vec![playback_pause_payload()];
            }
            if let Some(file_index) = reader.file_index {
                let pos = if reader.playback.paused {
                    reader.playback.position_ms
                } else {
                    reader.selected_start_ms().unwrap_or(0)
                };
                reader.playback.playing = true;
                reader.playback.paused = false;
                reader.playback.position_ms = pos;
                return vec![playback_play_payload(file_index, pos)];
            }
        }
        Action::StartLive => {
            if app.worker_down() {
                app.status = t(app.lang, "status.worker_down").into();
                return Vec::new();
            }
            if !app.connection.has_capability("live_local_capture_v1") {
                app.status = t(app.lang, "live.unsupported").into();
                app.log(app.status.clone());
                return Vec::new();
            }
            if app.live_running() {
                return dispatch(app, Action::StopLive);
            }
            if app.running() {
                return Vec::new();
            }
            app.activity.start(JobKind::Live);
            app.live = crate::results::LiveTuiState {
                open: true,
                state: "starting".into(),
                session_dir: None,
                finals: Vec::new(),
                partial: None,
                notice: t(app.lang, "live.starting").into(),
            };
            app.scroll.insert(AreaId::Live, 0);
            app.status = app.live.notice.clone();
            return vec![live_start_payload(app)];
        }
        Action::StopLive => {
            if app.live_running() && app.activity.stop() {
                app.live.state = "stopping".into();
                app.live.notice = t(app.lang, "live.stopping").into();
                app.status = app.live.notice.clone();
                return vec![live_stop_payload()];
            }
        }
        Action::CloseLive => {
            if app.live_running() {
                return dispatch(app, Action::StopLive);
            }
            app.live.open = false;
        }
        Action::Scroll(AreaId::Results, delta) => {
            let index = app.result_cursor.saturating_add_signed(delta as isize);
            return dispatch(app, Action::SelectResult(index));
        }
        Action::Reconnect => app.request_reconnect(),
        Action::ForceStop => {
            app.stop_confirmation = true;
        }
        Action::ConfirmStop(confirmed) => {
            app.stop_confirmation = false;
            if confirmed {
                app.worker_failed(t(app.lang, "status.force_stopping").into());
                app.worker_stop_requested = true;
                app.reconnect_requested = true;
            }
        }
        Action::QueueActions => {
            if app.running() {
                return dispatch(app, Action::ShowPath(true));
            }
            open_command_menu(app, "/queue-actions");
        }
        Action::ShowPath(show) => {
            app.show_path = show && app.queue.selected_index().is_some();
            app.scroll.insert(AreaId::Path, 0);
        }
        Action::Run(selection) => return app.begin_batch(selection, false),
        Action::ConfirmRerun(confirmed) => {
            let id = app.rerun_confirmation.take();
            if confirmed && id.is_some() && id == app.queue.selected {
                return app.begin_batch(RunSelection::Selected, true);
            }
        }
        Action::UndoRemove => {
            if app.queue.undo_remove() {
                app.status = t(app.lang, "queue.restored").into();
            }
        }
        Action::AddFiles => {
            app.page = Page::Processing;
            app.command_menu = None;
            app.input
                .open(crate::input::InputMode::Paths, String::new());
            app.focus = Focus::Input;
        }
        Action::RetryInputs => {
            if let Some(original) = app.failed_inputs.last().cloned() {
                if app.submit_paths(original) {
                    app.failed_inputs.pop();
                }
            }
        }
        Action::Tab(page) => app.page = page,
        Action::SelectFile(index) => {
            if index < app.queue.items.len() {
                app.queue.select(index);
                app.focus = Focus::Queue;
            }
        }
        Action::RemoveFile(index) => {
            if index < app.queue.items.len() {
                app.queue.select(index);
                remove_selected_file(app);
            }
        }
        Action::OpenMenu(command) => {
            // A parameter without a choice menu (`/output <dir>`) is typed instead:
            // the command line is pre-filled the way the `/settings` menu does it.
            if !open_command_menu(app, command) && is_command(command) {
                app.input.open(
                    crate::input::InputMode::Argument(command),
                    format!("{command} "),
                );
                app.selected_command = 0;
                app.focus = Focus::Input;
            }
        }
        Action::MenuItem(index) => {
            if index < command_menu_options(app).len() {
                app.command_menu_index = index;
                apply_command_menu(app);
            }
        }
        Action::Suggestion(index) => {
            if let Some((command, _)) = command_suggestions(&app.input).get(index) {
                accept_command_suggestion(app, command);
            }
        }
        Action::ToggleMode(mode) => {
            app.llm_mode_cursor = LLM_MODES.iter().position(|(id, _)| *id == mode);
            if let Some(position) = app.llm_modes.iter().position(|item| item == mode) {
                app.llm_modes.remove(position);
            } else {
                app.llm_modes.push(mode.to_owned());
            }
            app.status = tf(
                app.lang,
                "status.llm_modes",
                &[("modes", &app.llm_modes.join(", "))],
            );
        }
        Action::Button(ButtonId::Start) => {
            return dispatch(app, Action::Run(RunSelection::Pending));
        }
        Action::Button(ButtonId::Stop) => {
            // One graceful cancel per batch: the worker answers `cancelling`, which
            // also sets `cancelled`, so a repeated Esc within the double-press
            // window does not queue more cancels behind the first.
            if app.running() && !app.llm_running() && app.activity.stop() {
                app.cancelled = true;
                return vec![json!({"type": "cancel"})];
            }
        }
        Action::Button(ButtonId::RunLlm) => {
            return request_llm(app);
        }
        Action::Button(ButtonId::CancelLlm) => {
            if esc_should_soft_cancel(app) {
                app.activity.stop();
                app.status = t(app.lang, "status.llm_cancelling").into();
                return vec![json!({"type": "llm_cancel"})];
            }
        }
        Action::Button(ButtonId::ClearQueue) => {
            if !app.running() {
                clear_queue(app);
                app.log(app.status.clone());
            }
        }
        Action::FocusInput => {
            app.focus = Focus::Input;
            if app.input.mode == crate::input::InputMode::Hidden {
                app.input
                    .open(crate::input::InputMode::Paths, String::new());
            }
        }
        Action::Button(ButtonId::ClearLog) => app.logs.clear(),
        Action::ToggleLang => Setting::Language(app.lang.toggle()).apply(app),
        Action::Help => app.help_open = !app.help_open,
        Action::CloseNotes => app.update_notes = None,
        Action::NotesLanguage(lang) => {
            if let Some(offset) = app.update_notes.as_ref().and_then(|n| n.offset(lang)) {
                app.scroll.insert(AreaId::Notes, offset);
            }
        }
        // The Settings list is a cursor list: the wheel moves the cursor and the list
        // slides to keep it visible, so wheel and arrows can never fight each other.
        // One tick (any magnitude: the wheel sends ±3 lines) moves exactly one row.
        Action::Scroll(AreaId::Settings, delta) => {
            let last = setting_rows(app).len().saturating_sub(1);
            app.settings_cursor = (app.settings_cursor as i64 + i64::from(delta.signum()))
                .clamp(0, last as i64) as usize;
        }
        Action::Scroll(area, delta) => {
            if area == AreaId::Log && delta < 0 {
                app.log_follow = false;
            }
            let offset = app.scroll.entry(area).or_default();
            *offset = (i64::from(*offset) + i64::from(delta)).clamp(0, i64::from(u16::MAX)) as u16;
        }
        Action::LlmInput(index) => {
            if index < llm_input_files(app).len() {
                app.llm_input_cursor = index;
                app.llm_mode_cursor = None;
            }
        }
        Action::RemoveLlmInput(index) => {
            // Only files added with `/llm-file` can go; session results are the
            // transcription's own output and leave with `/clear`.
            let files = llm_input_files(app);
            let Some(path) = files.get(index) else {
                return Vec::new();
            };
            if app.result_files.contains(path) {
                app.status = t(app.lang, "llm.cannot_remove_session").into();
                return Vec::new();
            }
            app.llm_extra_files.retain(|item| item != path);
            app.llm_input_cursor = index.min(llm_input_files(app).len().saturating_sub(1));
            app.status = tf(app.lang, "llm.removed", &[("name", &short_name(path))]);
        }
        Action::EditCommand(command) => {
            app.command_menu = None;
            app.input.open(
                crate::input::InputMode::Argument(command),
                format!("{command} "),
            );
            app.selected_command = 0;
            app.focus = Focus::Input;
        }
        Action::SettingsRow(index) => {
            let rows = setting_rows(app);
            if let Some(row) = rows.get(index) {
                let action = row.action.clone();
                app.settings_cursor = index;
                return dispatch(app, action);
            }
        }
        Action::ToggleSetting(name) => {
            // Each flip is exactly what the matching command does, status included.
            let setting = match name {
                "mouse" => Setting::Mouse(!app.mouse_enabled),
                "pets" => {
                    toggle_pets(app);
                    return Vec::new();
                }
                "subtitle_split" => Setting::SubtitleSplit(!app.subtitle_sentence_split),
                "llm_tools" => Setting::LlmTools(!app.llm_allow_tools),
                _ => return Vec::new(),
            };
            setting.apply(app);
        }
    }
    Vec::new()
}
