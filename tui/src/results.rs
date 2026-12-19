//! Сохранённые файлы и безопасный запуск системного просмотрщика.
use crate::{
    app::App,
    i18n::{t, tf},
};
use serde_json::Value;
use std::{
    collections::{BTreeMap, HashSet},
    io,
    path::Path,
    process::{Command, Stdio},
    sync::mpsc,
};

/// One timed word in a transcript segment (half-open `[start_ms, end_ms)` and
/// UTF-16 code-unit span `[from_utf16, to_utf16)` relative to `segment.text`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct ReaderWord {
    pub(crate) start_ms: u64,
    pub(crate) end_ms: u64,
    pub(crate) from_utf16: usize,
    pub(crate) to_utf16: usize,
}

/// One transcript segment in the TUI full-screen reader.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct ReaderSegment {
    pub(crate) id: usize,
    pub(crate) start_ms: u64,
    pub(crate) end_ms: u64,
    pub(crate) text: String,
    pub(crate) speaker: Option<String>,
    pub(crate) words: Vec<ReaderWord>,
}

/// Playback status reported by the worker (`playback_state`).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct PlaybackState {
    pub(crate) playing: bool,
    pub(crate) paused: bool,
    pub(crate) position_ms: u64,
    pub(crate) file_index: Option<usize>,
    pub(crate) error: Option<String>,
}

/// Full-screen transcript reader state (opened on demand from the Results list).
#[derive(Clone, Debug)]
pub(crate) struct TranscriptReader {
    pub(crate) path: String,
    pub(crate) file_index: Option<usize>,
    pub(crate) loading: bool,
    pub(crate) pending_chunks: BTreeMap<usize, Vec<ReaderSegment>>,
    pub(crate) segments: Vec<ReaderSegment>,
    pub(crate) plain_fallback: String,
    pub(crate) cursor_seg: usize,
    pub(crate) cursor_word: Option<usize>,
    pub(crate) playback: PlaybackState,
    pub(crate) notice: String,
}

/// State of local microphone Live transcription (`/live`) in the TUI.
#[derive(Clone, Debug, Default)]
pub(crate) struct LiveTuiState {
    pub(crate) open: bool,
    pub(crate) state: String,
    pub(crate) session_dir: Option<String>,
    pub(crate) finals: Vec<(String, String, Option<String>)>,
    pub(crate) partial: Option<(String, u64, String)>,
    pub(crate) notice: String,
}

/// Maps UTF-16 code unit offsets `[from_utf16, to_utf16)` into valid UTF-8 byte
/// indices in `text` (safe for non-BMP characters such as `"🎙 "`).
pub(crate) fn utf16_to_byte_span(
    text: &str,
    from_utf16: usize,
    to_utf16: usize,
) -> Option<(usize, usize)> {
    if to_utf16 <= from_utf16 {
        return None;
    }
    let mut u16_pos = 0usize;
    let mut start_byte = None;
    let mut end_byte = None;
    for (byte_idx, ch) in text.char_indices() {
        if start_byte.is_none() && u16_pos == from_utf16 {
            start_byte = Some(byte_idx);
        }
        let next_u16 = u16_pos + ch.len_utf16();
        if end_byte.is_none() && next_u16 == to_utf16 {
            end_byte = Some(byte_idx + ch.len_utf8());
            break;
        }
        u16_pos = next_u16;
    }
    match (start_byte, end_byte) {
        (Some(s), Some(e)) if s < e => Some((s, e)),
        _ => None,
    }
}

pub(crate) fn parse_timeline_segments(raw: &Value) -> Vec<ReaderSegment> {
    let Some(items) = raw.as_array() else {
        return Vec::new();
    };
    let mut out = Vec::with_capacity(items.len());
    for item in items {
        let Some(id) = item["id"].as_u64().map(|v| v as usize) else {
            continue;
        };
        let start_ms = item["startMs"].as_u64().unwrap_or(0);
        let end_ms = item["endMs"].as_u64().unwrap_or(start_ms).max(start_ms);
        let Some(text) = item["text"].as_str() else {
            continue;
        };
        let speaker = item["speaker"]
            .as_str()
            .filter(|s| !s.is_empty())
            .map(str::to_owned);
        let words = item["words"]
            .as_array()
            .map(|arr| {
                arr.iter()
                    .filter_map(|w| {
                        let ws = w["startMs"].as_u64()?;
                        let we = w["endMs"].as_u64()?;
                        let from = w["fromUtf16"].as_u64()? as usize;
                        let to = w["toUtf16"].as_u64()? as usize;
                        if we > ws && to > from {
                            Some(ReaderWord {
                                start_ms: ws,
                                end_ms: we,
                                from_utf16: from,
                                to_utf16: to,
                            })
                        } else {
                            None
                        }
                    })
                    .collect::<Vec<_>>()
            })
            .unwrap_or_default();
        out.push(ReaderSegment {
            id,
            start_ms,
            end_ms,
            text: text.to_owned(),
            speaker,
            words,
        });
    }
    out
}

impl TranscriptReader {
    pub(crate) fn open(path: String, file_index: Option<usize>, request_timeline: bool) -> Self {
        let plain_fallback = std::fs::read_to_string(&path).unwrap_or_default();
        Self {
            path,
            file_index,
            loading: request_timeline && file_index.is_some(),
            pending_chunks: BTreeMap::new(),
            segments: Vec::new(),
            plain_fallback,
            cursor_seg: 0,
            cursor_word: None,
            playback: PlaybackState::default(),
            notice: String::new(),
        }
    }

    pub(crate) fn has_word_timestamps(&self) -> bool {
        self.segments.iter().any(|seg| !seg.words.is_empty())
    }

    /// Consumes a `timeline_chunk` event if it matches this reader's `file_index`.
    /// Merges split segments with the same `id` when `last == true`.
    pub(crate) fn apply_chunk(
        &mut self,
        file_index: usize,
        seq: usize,
        raw_segments: &Value,
        last: bool,
    ) -> bool {
        if self.file_index != Some(file_index) {
            return false;
        }
        let parsed = parse_timeline_segments(raw_segments);
        self.pending_chunks.insert(seq, parsed);
        if !last {
            return true;
        }
        // Validate contiguous sequence 0..=seq before committing.
        if (0..=seq).any(|expected| !self.pending_chunks.contains_key(&expected)) {
            self.pending_chunks.clear();
            self.loading = false;
            return true;
        }
        let mut merged: Vec<ReaderSegment> = Vec::new();
        for (_, chunk_segs) in std::mem::take(&mut self.pending_chunks) {
            for seg in chunk_segs {
                if let Some(existing) = merged.iter_mut().find(|s| s.id == seg.id) {
                    existing.words.extend(seg.words);
                    if existing.text.is_empty() && !seg.text.is_empty() {
                        existing.text = seg.text;
                    }
                    existing.end_ms = existing.end_ms.max(seg.end_ms);
                } else {
                    merged.push(seg);
                }
            }
        }
        self.segments = merged;
        self.loading = false;
        self.reset_cursor();
        true
    }

    pub(crate) fn reset_cursor(&mut self) {
        self.cursor_seg = 0;
        self.cursor_word = self
            .segments
            .first()
            .and_then(|seg| (!seg.words.is_empty()).then_some(0));
    }

    pub(crate) fn next_target(&mut self) {
        if self.segments.is_empty() {
            return;
        }
        let seg = &self.segments[self.cursor_seg.min(self.segments.len() - 1)];
        if let Some(word_idx) = self.cursor_word {
            if word_idx + 1 < seg.words.len() {
                self.cursor_word = Some(word_idx + 1);
                return;
            }
        }
        if self.cursor_seg + 1 < self.segments.len() {
            self.cursor_seg += 1;
            self.cursor_word = (!self.segments[self.cursor_seg].words.is_empty()).then_some(0);
        }
    }

    pub(crate) fn prev_target(&mut self) {
        if self.segments.is_empty() {
            return;
        }
        if let Some(word_idx) = self.cursor_word {
            if word_idx > 0 {
                self.cursor_word = Some(word_idx - 1);
                return;
            }
        }
        if self.cursor_seg > 0 {
            self.cursor_seg -= 1;
            let prev = &self.segments[self.cursor_seg];
            self.cursor_word = prev.words.len().checked_sub(1);
        }
    }

    pub(crate) fn select_target(&mut self, seg_idx: usize, word_idx: Option<usize>) {
        if self.segments.is_empty() {
            return;
        }
        self.cursor_seg = seg_idx.min(self.segments.len() - 1);
        let seg = &self.segments[self.cursor_seg];
        self.cursor_word = word_idx.filter(|&idx| idx < seg.words.len());
        if self.cursor_word.is_none() && !seg.words.is_empty() {
            self.cursor_word = Some(0);
        }
    }

    pub(crate) fn selected_start_ms(&self) -> Option<u64> {
        let seg = self.segments.get(self.cursor_seg)?;
        if let Some(word_idx) = self.cursor_word {
            if let Some(word) = seg.words.get(word_idx) {
                return Some(word.start_ms);
            }
        }
        Some(seg.start_ms)
    }

    /// Half-open `[start_ms, end_ms)` lookup matching `PlaybackTimeline.active`.
    pub(crate) fn active_at(&self, position_ms: u64) -> Option<(usize, Option<usize>)> {
        for (seg_idx, seg) in self.segments.iter().enumerate() {
            if position_ms < seg.start_ms || position_ms >= seg.end_ms {
                continue;
            }
            if seg.words.is_empty() {
                return Some((seg_idx, None));
            }
            for (w_idx, word) in seg.words.iter().enumerate() {
                if position_ms >= word.start_ms && position_ms < word.end_ms {
                    return Some((seg_idx, Some(w_idx)));
                }
            }
            return None;
        }
        None
    }
}

pub(crate) fn format_time_ms(ms: u64) -> String {
    let secs = ms / 1000;
    let h = secs / 3600;
    let m = (secs % 3600) / 60;
    let s = secs % 60;
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m:02}:{s:02}")
    }
}

/// `canonicalize` on Windows returns verbatim paths (`\\?\C:\…`). explorer.exe
/// does not understand them, and they look alien in the UI. The prefix is
/// dropped only for drive and UNC paths, where the plain form names the same
/// file; anything else keeps it.
pub(crate) fn without_verbatim_prefix(path: &str) -> String {
    if let Some(unc) = path.strip_prefix(r"\\?\UNC\") {
        return format!(r"\\{unc}");
    }
    match path.strip_prefix(r"\\?\") {
        Some(rest)
            if rest.as_bytes().get(1) == Some(&b':')
                && rest.as_bytes().first().is_some_and(u8::is_ascii_alphabetic) =>
        {
            rest.to_owned()
        }
        _ => path.to_owned(),
    }
}

/// `fs::canonicalize` without the Windows verbatim prefix.
pub(crate) fn canonical_path(path: &Path) -> io::Result<std::path::PathBuf> {
    let path = path.canonicalize()?;
    Ok(match path.to_str() {
        Some(text) if cfg!(windows) => without_verbatim_prefix(text).into(),
        _ => path,
    })
}

/// explorer.exe exits with 1 even after it opened the target and reports real
/// problems in its own window, so on Windows the exit code says nothing.
fn opener_failed(status: std::process::ExitStatus) -> bool {
    !cfg!(windows) && !status.success()
}

pub(crate) fn result_command(path: &Path, folder: bool) -> io::Result<Command> {
    let path = canonical_path(path)?;
    if !path.is_file() {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "not a regular file",
        ));
    }
    if !folder
        && !matches!(
            path.extension()
                .and_then(|x| x.to_str())
                .map(str::to_ascii_lowercase)
                .as_deref(),
            Some("txt" | "md" | "srt" | "vtt")
        )
    {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "only text results can be opened",
        ));
    }
    let target = if folder {
        path.parent()
            .ok_or_else(|| io::Error::other("no parent directory"))?
    } else {
        &path
    };
    #[cfg(target_os = "macos")]
    let mut command = {
        let mut c = Command::new("open");
        c.arg("--");
        c
    };
    #[cfg(target_os = "windows")]
    let mut command = Command::new("explorer.exe");
    #[cfg(not(any(target_os = "macos", target_os = "windows")))]
    let mut command = Command::new("xdg-open");
    command
        .arg(target)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    Ok(command)
}

impl App {
    pub(crate) fn saved_results(&self) -> Vec<String> {
        let mut seen = HashSet::new();
        self.result_files
            .iter()
            .chain(&self.llm_saved_files)
            .filter(|p| seen.insert(p.as_str()))
            .cloned()
            .collect()
    }

    pub(crate) fn open_selected_result(&mut self, folder: bool) {
        if self.result_opening.is_some() {
            return;
        }
        let Some(path) = self.saved_results().get(self.result_cursor).cloned() else {
            return;
        };
        let (sender, receiver) = mpsc::sync_channel(1);
        self.result_opening = Some(receiver);
        self.result_notice = t(self.lang, "results.opening").into();
        // Filesystem checks and the desktop opener must not stall terminal frames.
        std::thread::spawn(move || {
            let result = result_command(Path::new(&path), folder)
                .and_then(|mut command| {
                    let mut child = command.spawn()?;
                    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
                    loop {
                        if let Some(status) = child.try_wait()? {
                            return if opener_failed(status) {
                                Err(io::Error::other(format!("opener exited with {status}")))
                            } else {
                                Ok(())
                            };
                        }
                        if std::time::Instant::now() >= deadline {
                            // Некоторые просмотрщики живут, пока открыто окно. Reap отдельно.
                            std::thread::spawn(move || {
                                let _ = child.wait();
                            });
                            return Ok(());
                        }
                        std::thread::sleep(std::time::Duration::from_millis(25));
                    }
                })
                .map_err(|error| format!("{path}: {error}"));
            let _ = sender.send(result);
        });
    }

    pub(crate) fn poll_result_opening(&mut self) {
        let Some(receiver) = &self.result_opening else {
            return;
        };
        let result = match receiver.try_recv() {
            Ok(result) => result,
            Err(mpsc::TryRecvError::Empty) => return,
            Err(mpsc::TryRecvError::Disconnected) => {
                Err(t(self.lang, "status.unknown_error").into())
            }
        };
        self.result_opening = None;
        self.result_notice = match result {
            Ok(()) => t(self.lang, "results.opened").into(),
            Err(error) => tf(self.lang, "results.open_error", &[("error", &error)]),
        };
        self.status = self.result_notice.clone();
        self.log(self.status.clone());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{action::Action, app::dispatch, commands::clear_queue};

    #[test]
    fn opener_preserves_one_literal_path_and_rejects_missing_or_unsafe_targets() {
        let dir = crate::settings::isolated_config_dir();
        let path = dir.join("Запись ; & (1).TXT");
        std::fs::write(&path, "result").unwrap();
        let canonical = canonical_path(&path).unwrap();
        let command = result_command(&path, false).unwrap();
        assert!(command.get_args().any(|arg| arg == canonical.as_os_str()));
        assert!(result_command(&dir.join("missing.txt"), false).is_err());
        assert!(result_command(&dir, false).is_err());
        let unsafe_file = dir.join("program.sh");
        std::fs::write(&unsafe_file, "exit").unwrap();
        assert!(result_command(&unsafe_file, false).is_err());
        let folder = result_command(&path, true).unwrap();
        assert!(folder
            .get_args()
            .any(|arg| arg == canonical.parent().unwrap().as_os_str()));
    }

    #[test]
    fn verbatim_prefixes_are_removed_only_where_the_plain_form_means_the_same() {
        assert_eq!(
            without_verbatim_prefix(r"\\?\C:\Записи\a.txt"),
            r"C:\Записи\a.txt"
        );
        assert_eq!(
            without_verbatim_prefix(r"\\?\UNC\server\share\a.txt"),
            r"\\server\share\a.txt"
        );
        // Not a drive path: the prefix is load-bearing (device paths, volume GUIDs).
        assert_eq!(
            without_verbatim_prefix(r"\\?\Volume{1234}\a.txt"),
            r"\\?\Volume{1234}\a.txt"
        );
        assert_eq!(without_verbatim_prefix("/tmp/a.txt"), "/tmp/a.txt");
    }

    #[cfg(unix)]
    #[test]
    fn a_failing_opener_is_reported() {
        use std::os::unix::process::ExitStatusExt;
        assert!(opener_failed(std::process::ExitStatus::from_raw(1 << 8)));
        assert!(!opener_failed(std::process::ExitStatus::from_raw(0)));
    }

    #[cfg(windows)]
    #[test]
    fn explorer_exit_code_one_is_not_a_failure() {
        use std::os::windows::process::ExitStatusExt;
        assert!(!opener_failed(std::process::ExitStatus::from_raw(1)));
    }

    #[test]
    fn picker_keeps_all_results_after_clear_and_is_modal() {
        let mut app = crate::test_support::ready_app();
        app.result_files = vec!["/a.txt".into(), "/b.vtt".into()];
        app.llm_saved_files = vec!["/b.vtt".into(), "/summary.txt".into()];
        clear_queue(&mut app);
        assert_eq!(
            app.saved_results(),
            vec!["/a.txt", "/b.vtt", "/summary.txt"]
        );
        dispatch(&mut app, Action::ShowResults(true));
        dispatch(&mut app, Action::AddFiles);
        crate::commands::paste_input(&mut app, "/unwanted.wav");
        assert!(app.input.is_empty());
        assert!(app.pending_inputs.is_empty());
        dispatch(&mut app, Action::SelectResult(2));
        assert_eq!(app.result_cursor, 2);
        dispatch(&mut app, Action::ShowResults(false));
        assert!(!app.results_open);
        assert_eq!(app.saved_results().len(), 3);
    }
}
