//! One shared time origin, one participant per file. Never mix audio for ASR.
use std::fmt::Write as _;
use std::fs::File;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;

use gigastt_core::export::{self, ExportFormat, RenderOpts, Segment};
use gigastt_core::inference::TranscribeResult;

use super::{
    check_cancelled, output_path, push_subtitle_time, stage_output, FileResult, OutputFile,
    ResultSegments, ValidatedRequest,
};

#[derive(Default)]
pub(super) struct Podcast {
    tracks: usize,
    duration: f64,
    turns: Vec<Segment>,
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    pub(super) languages: Vec<super::LanguageSegment>,
}

impl Podcast {
    pub(super) fn push(
        &mut self,
        track: TranscribeResult,
        fallback: Option<f64>,
    ) -> Result<(), String> {
        let speaker = u32::try_from(self.tracks + 1).map_err(|_| "Слишком много дорожек")?;
        let duration = if track.duration_s.is_finite() && track.duration_s > 0.0 {
            track.duration_s
        } else {
            fallback.unwrap_or_default()
        };
        let mut turns = export::to_transcript_segments(&track.words);
        if turns.is_empty() && !track.text.trim().is_empty() {
            if duration <= 0.0 {
                return Err("Нет временных меток для реплик".into());
            }
            turns.push(Segment {
                start: 0.0,
                end: duration,
                text: track.text,
                words: vec![],
                speaker: None,
            });
        }
        for turn in &mut turns {
            turn.speaker = Some(speaker);
        }
        self.turns.extend(
            turns
                .into_iter()
                .filter(|turn| !turn.text.trim().is_empty()),
        );
        self.duration = self.duration.max(duration);
        self.tracks += 1;
        Ok(())
    }

    pub(super) fn finish(
        mut self,
        request: &ValidatedRequest,
        cancelled: &AtomicBool,
    ) -> Result<FileResult, String> {
        check_cancelled(cancelled)?;
        if self.tracks != request.inputs.len() || self.tracks < 2 {
            return Err("Распознаны не все дорожки подкаста".into());
        }
        if self.turns.is_empty() {
            return Err("На дорожках не найдено речи".into());
        }
        // Stable ties retain the original queue order, including true overlaps.
        self.turns.sort_by(|a, b| a.start.total_cmp(&b.start));
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        self.languages.sort_by(|a, b| a.start.total_cmp(&b.start));
        let transcript = self
            .turns
            .iter()
            .map(labelled)
            .collect::<Vec<_>>()
            .join("\n\n");
        // Split each turn separately before labelling words: the standard cue
        // builder would otherwise add its own [SPEAKER_N] prefix.
        let mut cues = Vec::new();
        if request
            .formats
            .iter()
            .any(|f| matches!(f, ExportFormat::Srt | ExportFormat::Vtt))
        {
            let opts = RenderOpts::default();
            for turn in &self.turns {
                if turn.words.is_empty() {
                    cues.push(turn.clone());
                    continue;
                }
                for mut cue in export::to_segments(
                    &turn.words,
                    opts.max_chars_per_line,
                    opts.max_words_per_line,
                ) {
                    cue.speaker = turn.speaker;
                    cues.push(cue);
                }
            }
            cues.sort_by(|a, b| a.start.total_cmp(&b.start).then(a.speaker.cmp(&b.speaker)));
        }
        for turn in &mut self.turns {
            for word in &mut turn.words {
                word.speaker = turn.speaker;
            }
        }
        let mut staged = Vec::new();
        for &format in &request.formats {
            check_cancelled(cancelled)?;
            let content = match format {
                ExportFormat::Txt => transcript.clone(),
                ExportFormat::Md => format!("# Подкаст\n\n{transcript}\n"),
                ExportFormat::Srt | ExportFormat::Vtt => {
                    subtitles(&cues, format == ExportFormat::Vtt)
                }
                ExportFormat::Json => self.json(&transcript),
            };
            staged.push(
                stage_output(&request.output_dir, content.as_bytes())
                    .map_err(|error| format!("Не удалось сохранить подкаст ({format}): {error}"))?,
            );
        }
        let outputs = publish(request, staged, cancelled)?;
        Ok(FileResult {
            input_path: "Подкаст".into(),
            tracks: Some(request.inputs.clone()),
            file_id: None,
            transcript,
            outputs,
            segments: Some(ResultSegments::Regular(self.turns)),
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            language_segments: (!self.languages.is_empty()).then_some(self.languages),
        })
    }

    fn json(&self, transcript: &str) -> String {
        let mut words = self
            .turns
            .iter()
            .flat_map(|turn| &turn.words)
            .collect::<Vec<_>>();
        words.sort_by(|a, b| a.start.total_cmp(&b.start).then(a.speaker.cmp(&b.speaker)));
        let mut json = serde_json::json!({"text": transcript, "duration": self.duration, "words": words, "segments": self.turns});
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if !self.languages.is_empty() {
            json["language_segments"] = serde_json::json!(self.languages);
        }
        json.to_string()
    }
}

fn labelled(turn: &Segment) -> String {
    format!(
        "Спикер №{}: {}",
        turn.speaker.expect("track number"),
        turn.text.trim()
    )
}

fn subtitles(cues: &[Segment], vtt: bool) -> String {
    let mut output = if vtt {
        String::from("WEBVTT\n\n")
    } else {
        String::new()
    };
    let separator = if vtt { '.' } else { ',' };
    for (index, cue) in cues.iter().enumerate() {
        if !vtt {
            writeln!(output, "{}", index + 1).unwrap();
        }
        push_subtitle_time(&mut output, cue.start, separator);
        output.push_str(" --> ");
        push_subtitle_time(&mut output, cue.end, separator);
        writeln!(output, "\n{}\n", labelled(cue)).unwrap();
    }
    output
}

#[cfg(unix)]
pub(super) fn file_id(metadata: &std::fs::Metadata) -> (u64, u64) {
    use std::os::unix::fs::MetadataExt;
    (metadata.dev(), metadata.ino())
}

#[cfg(unix)]
fn rollback(path: &Path, published: File) -> io::Result<()> {
    // Keep the inode alive and compare the directory entry, not a symlink target.
    // POSIX has no atomic compare-and-unlink; check immediately before unlink.
    let original = file_id(&published.metadata()?);
    match path.symlink_metadata() {
        Ok(current) if file_id(&current) == original => std::fs::remove_file(path),
        Ok(_) => Ok(()),
        Err(err) if err.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(err) => Err(err),
    }
}

#[cfg(windows)]
pub(super) fn file_id(file: &File) -> io::Result<(u64, [u8; 16])> {
    use std::os::windows::io::AsRawHandle;
    use windows_sys::Win32::Storage::FileSystem::{
        FileIdInfo, GetFileInformationByHandleEx, FILE_ID_INFO,
    };
    // ReFS IDs need all 128 bits. The handle also pins the ID during rollback.
    let mut info = FILE_ID_INFO::default();
    // SAFETY: the live file handle and writable buffer match FileIdInfo.
    let ok = unsafe {
        GetFileInformationByHandleEx(
            file.as_raw_handle(),
            FileIdInfo,
            std::ptr::from_mut(&mut info).cast(),
            std::mem::size_of::<FILE_ID_INFO>() as u32,
        )
    };
    if ok == 0 {
        return Err(io::Error::last_os_error());
    }
    Ok((info.VolumeSerialNumber, info.FileId.Identifier))
}

#[cfg(windows)]
fn rollback(path: &Path, published: File) -> io::Result<()> {
    use std::os::windows::{fs::OpenOptionsExt, io::AsRawHandle};
    use windows_sys::Win32::Storage::FileSystem::{
        FileDispositionInfo, SetFileInformationByHandle, DELETE, FILE_DISPOSITION_INFO,
        FILE_FLAG_OPEN_REPARSE_POINT, FILE_READ_ATTRIBUTES,
    };
    let current = match File::options()
        .access_mode(DELETE | FILE_READ_ATTRIBUTES)
        .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT)
        .open(path)
    {
        Ok(file) => file,
        Err(err) if err.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(err) => return Err(err),
    };
    if file_id(&current)? != file_id(&published)? {
        return Ok(());
    }
    // Delete by the checked handle, without resolving the path a second time.
    let info = FILE_DISPOSITION_INFO { DeleteFile: true };
    // SAFETY: current has DELETE access and info matches FileDispositionInfo.
    let ok = unsafe {
        SetFileInformationByHandle(
            current.as_raw_handle(),
            FileDispositionInfo,
            std::ptr::from_ref(&info).cast(),
            std::mem::size_of::<FILE_DISPOSITION_INFO>() as u32,
        )
    };
    if ok == 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

// Choose a common suffix, but never trust a preflight check for exclusivity.
fn publish(
    request: &ValidatedRequest,
    staged: Vec<tempfile::NamedTempFile>,
    cancelled: &AtomicBool,
) -> Result<Vec<OutputFile>, String> {
    if staged.len() != request.formats.len() {
        return Err("Не все форматы подкаста подготовлены".into());
    }
    let paths = (0..=u32::MAX)
        .map(|suffix| {
            request
                .formats
                .iter()
                .map(|&f| output_path(&request.output_dir, "podcast".as_ref(), f, suffix))
                .collect::<Vec<PathBuf>>()
        })
        .find(|paths| paths.iter().all(|p| p.symlink_metadata().is_err()))
        .ok_or("Нет свободного имени для подкаста")?;
    let mut published = Vec::new();
    let mut outputs = Vec::new();
    let result = (|| {
        for ((file, path), format) in staged.into_iter().zip(&paths).zip(&request.formats) {
            check_cancelled(cancelled)?;
            let handle = file
                .persist_noclobber(path)
                .map_err(|err| format!("Не удалось сохранить подкаст ({format}): {}", err.error))?;
            published.push((path, handle));
            outputs.push(OutputFile {
                format: format.to_string(),
                path: path.to_string_lossy().into_owned(),
            });
        }
        check_cancelled(cancelled)
    })();
    if let Err(mut error) = result {
        for (path, handle) in published {
            if let Err(err) = rollback(path, handle) {
                error.push_str(&format!("\nНе удалось удалить {}: {err}", path.display()));
            }
        }
        return Err(error);
    }
    Ok(outputs)
}

#[cfg(test)]
mod tests {
    use super::*;
    use gigastt_core::inference::WordInfo;
    use std::fs;
    use std::path::Path;

    fn track(lines: &[(&str, f64, f64)], duration_s: f64) -> TranscribeResult {
        TranscribeResult {
            text: lines
                .iter()
                .map(|line| line.0)
                .collect::<Vec<_>>()
                .join(" "),
            words: lines
                .iter()
                .map(|&(s, a, b)| WordInfo::new(s, a, b, 0.9, None))
                .collect(),
            duration_s,
            confidence: None,
        }
    }

    fn request(dir: &Path) -> ValidatedRequest {
        let inputs = [dir.join("a.wav"), dir.join("b.wav")];
        for input in &inputs {
            fs::write(input, b"input").unwrap();
        }
        super::super::validate_request(
            serde_json::from_value(serde_json::json!({
                "job_id": "test", "model": "v3_e2e_rnnt", "inputs": inputs,
                "output_dir": dir, "formats": ["txt", "md", "srt", "vtt", "json"], "podcast": true,
            }))
            .unwrap(),
        )
        .unwrap()
    }

    #[test]
    fn podcast_interleaves_tracks_without_retiming_or_overwriting() {
        let dir = tempfile::tempdir().unwrap();
        let request = request(dir.path());
        let previous = dir.path().join("podcast.gigaam.srt");
        fs::write(&previous, b"previous").unwrap();
        let mut podcast = Podcast::default();
        podcast
            .push(
                track(&[("Вопрос.", 1., 3.), ("Дальше.", 7., 8.)], 10.),
                None,
            )
            .unwrap();
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 3);
        podcast
            .push(track(&[("Старт.", 0., 0.9), ("Вместе.", 1., 4.)], 4.), None)
            .unwrap();
        let result = podcast.finish(&request, &AtomicBool::new(false)).unwrap();
        assert_eq!(
            result.transcript,
            "Спикер №2: Старт.\n\nСпикер №1: Вопрос.\n\nСпикер №2: Вместе.\n\nСпикер №1: Дальше."
        );
        assert!(result.file_id.is_none());
        assert_eq!(result.tracks.unwrap().len(), 2);
        assert_eq!(result.outputs.len(), 5);
        assert_eq!(fs::read(previous).unwrap(), b"previous");
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 8);
        for file in result.outputs {
            assert!(file
                .path
                .ends_with(&format!("podcast.gigaam (1).{}", file.format)));
            let text = fs::read_to_string(file.path).unwrap();
            if file.format == "json" {
                let json: serde_json::Value = serde_json::from_str(&text).unwrap();
                assert_eq!(json["duration"], 10.);
                assert_eq!(json["text"], result.transcript);
                assert_eq!(json["words"][0]["speaker"], 2);
                assert_eq!(json["words"][1]["speaker"], 1);
                assert_eq!(json["words"][2]["end"], 4.);
            } else {
                assert_eq!(text.matches("Спикер №").count(), 4);
                assert!(text.find("Вопрос").unwrap() < text.find("Вместе").unwrap());
                if matches!(file.format.as_str(), "vtt" | "srt") {
                    assert_eq!(text.starts_with("WEBVTT"), file.format == "vtt");
                    let normalized = text.replace(',', ".");
                    assert!(
                        normalized.contains("00:00:01.000 --> 00:00:03.000\nСпикер №1: Вопрос.")
                    );
                    assert!(
                        normalized.contains("00:00:01.000 --> 00:00:04.000\nСпикер №2: Вместе.")
                    );
                }
            }
        }
    }

    #[test]
    fn podcast_reorders_split_cues_and_preserves_simultaneous_words() {
        let dir = tempfile::tempdir().unwrap();
        let request = request(dir.path());
        let mut podcast = Podcast::default();
        let long = (0..20)
            .map(|i| ("a", i as f64, i as f64 + 0.9))
            .collect::<Vec<_>>();
        podcast.push(track(&long, 20.), None).unwrap();
        podcast.push(track(&[("b", 2., 4.)], 4.), None).unwrap();
        let result = podcast.finish(&request, &AtomicBool::new(false)).unwrap();
        let srt = fs::read_to_string(dir.path().join("podcast.gigaam.srt")).unwrap();
        assert_eq!(srt.matches("Спикер №1").count(), 2);
        assert!(srt.find("Спикер №2: b").unwrap() < srt.rfind("Спикер №1").unwrap());
        assert!(srt.contains("3\n00:00:14,000"));
        let file = serde_json::to_value(result).unwrap();
        assert!(file.get("file_id").is_none());
        assert_eq!(file["tracks"], serde_json::json!(request.inputs));
        assert_eq!(file["segments"][0]["words"][2]["start"], 2.);
        let json = fs::read_to_string(dir.path().join("podcast.gigaam.json")).unwrap();
        let json: serde_json::Value = serde_json::from_str(&json).unwrap();
        assert_eq!(json["words"][2]["speaker"], 1);
        assert_eq!(json["words"][3]["speaker"], 2);
        assert_eq!(json["words"][3]["start"], 2.);
    }

    #[test]
    fn podcast_rollback_keeps_a_replacement_file() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("podcast.gigaam.txt");
        let published = stage_output(dir.path(), b"ours")
            .unwrap()
            .persist_noclobber(&path)
            .unwrap();
        fs::rename(&path, dir.path().join("moved.txt")).unwrap();
        fs::write(&path, b"new!").unwrap();
        rollback(&path, published).unwrap();
        assert_eq!(fs::read(path).unwrap(), b"new!");
    }

    #[cfg(unix)]
    #[test]
    fn podcast_rollback_does_not_follow_a_replacement_symlink() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("podcast.gigaam.txt");
        let moved = dir.path().join("moved.txt");
        let published = stage_output(dir.path(), b"ours")
            .unwrap()
            .persist_noclobber(&path)
            .unwrap();
        fs::rename(&path, &moved).unwrap();
        std::os::unix::fs::symlink(&moved, &path).unwrap();
        rollback(&path, published).unwrap();
        assert_eq!(fs::read_link(path).unwrap(), moved);
    }

    #[test]
    fn podcast_rolls_back_an_export_if_the_second_destination_is_taken() {
        let dir = tempfile::tempdir().unwrap();
        let mut request = request(dir.path());
        // Force a collision at persist_noclobber, after the name preflight.
        request.formats = vec![ExportFormat::Txt, ExportFormat::Txt];
        let staged = vec![
            stage_output(dir.path(), b"1").unwrap(),
            stage_output(dir.path(), b"2").unwrap(),
        ];
        assert!(publish(&request, staged, &AtomicBool::new(false)).is_err());
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 2);
    }

    #[test]
    fn podcast_never_exports_partial_cancelled_or_silent_jobs() {
        let dir = tempfile::tempdir().unwrap();
        for (complete, cancel, silent) in [
            (false, false, false),
            (true, true, false),
            (true, false, true),
        ] {
            let mut podcast = Podcast::default();
            let mut first = track(&[], 3.);
            if !silent {
                first = track(&[("Да.", 0., 2.)], 3.);
            }
            podcast.push(first, None).unwrap();
            if complete {
                podcast.push(track(&[], 4.), None).unwrap();
            }
            assert!(podcast
                .finish(&request(dir.path()), &AtomicBool::new(cancel))
                .is_err());
            assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 2);
        }
    }
}
