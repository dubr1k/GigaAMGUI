//! Registry of transcript results available in the current window session.
//!
//! The registry ties an opaque file identifier to its source audio, duration
//! and word-timed transcript segments. Segments are served a page at a time by
//! `get_transcript_page`, and playback resolves the source path from here.

use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex, MutexGuard};

use gigastt_core::inference::WordInfo;
use serde::Serialize;

const DEFAULT_LIMIT: usize = 100;
const MAX_LIMIT: usize = 500;
const UNKNOWN_RESULT: &str = "Результат не открыт или уже закрыт";

/// A word inside a segment, with a UTF-16 range into the segment's `text`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct TranscriptWord {
    pub from_utf16: usize,
    pub to_utf16: usize,
    pub start_ms: u64,
    pub end_ms: u64,
    pub origin: &'static str,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct TranscriptSegment {
    pub id: usize,
    pub text: String,
    pub start_ms: u64,
    pub end_ms: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub speaker: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub language: Option<String>,
    pub words: Vec<TranscriptWord>,
}

#[derive(Clone, Debug, Serialize)]
pub struct TranscriptPage {
    pub segments: Vec<TranscriptSegment>,
    pub total: usize,
    pub duration_ms: u64,
    pub available: bool,
}

/// Playback source of a registered result.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Source {
    pub path: PathBuf,
    pub duration_ms: u64,
}

/// Raw segment produced by recognition before word offsets are computed.
pub(crate) struct SegmentSource {
    pub text: String,
    pub start_ms: u64,
    pub end_ms: u64,
    pub speaker: Option<String>,
    pub words: Vec<WordInfo>,
}

/// Language of a time range in milliseconds (TinyASR only).
#[derive(Clone, Debug)]
pub(crate) struct LanguageRange {
    pub start_ms: u64,
    pub end_ms: u64,
    pub code: String,
}

pub(crate) struct ResultSource {
    pub file_id: String,
    pub path: PathBuf,
    pub duration_ms: u64,
    pub segments: Vec<SegmentSource>,
    pub languages: Vec<LanguageRange>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct FileIdentity {
    len: u64,
    digest: [u8; 32],
}

struct Entry {
    path: PathBuf,
    duration_ms: u64,
    segments: Vec<TranscriptSegment>,
    available: bool,
    identity: Option<FileIdentity>,
}

const PROBE_BYTES: u64 = 4096;
const SOURCE_CHANGED: &str = "Выбранный файл не совпадает с исходником результата";

/// A bounded check for accidental replacements, not a whole-file checksum.
fn file_identity(path: &Path) -> Option<FileIdentity> {
    identity_of(&mut std::fs::File::open(path).ok()?)
}

fn identity_of(file: &mut std::fs::File) -> Option<FileIdentity> {
    let metadata = file.metadata().ok()?;
    if !metadata.is_file() { return None; }
    let len = metadata.len();
    let mut context = ring::digest::Context::new(&ring::digest::SHA256);
    let mut buffer = [0u8; PROBE_BYTES as usize];
    let last = len.saturating_sub(PROBE_BYTES);
    let mut end = 0;
    for offset in [0, last / 2, last] {
        let start = offset.max(end);
        let next = (offset + PROBE_BYTES).min(len);
        if next <= start { continue; }
        if start != end { file.seek(SeekFrom::Start(start)).ok()?; }
        let chunk = &mut buffer[..(next - start) as usize];
        file.read_exact(chunk).ok()?;
        context.update(chunk);
        end = next;
    }
    let digest = context.finish();
    let mut bytes = [0u8; 32];
    bytes.copy_from_slice(digest.as_ref());
    Some(FileIdentity { len, digest: bytes })
}

static REGISTRY: LazyLock<Mutex<HashMap<String, Entry>>> = LazyLock::new(|| Mutex::new(HashMap::new()));

fn lock() -> MutexGuard<'static, HashMap<String, Entry>> {
    REGISTRY.lock().unwrap_or_else(|error| error.into_inner())
}

pub(crate) fn seconds_to_ms(seconds: f64) -> u64 {
    if seconds.is_finite() && seconds > 0.0 {
        (seconds * 1000.0).round() as u64
    } else {
        0
    }
}

/// Locate each recognized word within the display text in order. Words that
/// were rewritten or dropped by formatting keep their timestamps out of the
/// highlight map instead of being placed at a wrong position.
fn map_words(text: &str, words: &[WordInfo]) -> Vec<TranscriptWord> {
    let mut mapped = Vec::new();
    let mut cursor = 0usize;
    let mut utf16 = 0usize;
    for word in words {
        let needle = word.word.trim();
        if needle.is_empty() || cursor > text.len() {
            continue;
        }
        let Some(relative) = text[cursor..].find(needle) else { continue };
        let start = cursor + relative;
        let end = start + needle.len();
        utf16 += text[cursor..start].encode_utf16().count();
        let from_utf16 = utf16;
        let to_utf16 = from_utf16 + needle.encode_utf16().count();
        cursor = end;
        utf16 = to_utf16;
        if to_utf16 <= from_utf16
            || !word.start.is_finite()
            || !word.end.is_finite()
            || word.start < 0.0
            || word.end <= word.start
        {
            continue;
        }
        let start_ms = seconds_to_ms(word.start);
        let end_ms = seconds_to_ms(word.end);
        mapped.push(TranscriptWord { from_utf16, to_utf16, start_ms, end_ms, origin: "asr" });
    }
    mapped
}

fn language_at(languages: &[LanguageRange], at_ms: u64) -> Option<String> {
    languages
        .iter()
        .find(|range| range.start_ms <= at_ms && at_ms < range.end_ms)
        .map(|range| range.code.clone())
}

fn build_segment(id: usize, source: SegmentSource, languages: &[LanguageRange]) -> TranscriptSegment {
    let start_ms = source.start_ms;
    let end_ms = source.end_ms.max(start_ms);
    let words = map_words(&source.text, &source.words);
    let at_ms = words
        .first()
        .map(|word| word.start_ms + (word.end_ms - word.start_ms) / 2)
        .unwrap_or(start_ms);
    let language = if languages.is_empty() { None } else { language_at(languages, at_ms) };
    TranscriptSegment { id, text: source.text, start_ms, end_ms, speaker: source.speaker, language, words }
}

fn build_all(sources: Vec<SegmentSource>, languages: &[LanguageRange]) -> Vec<TranscriptSegment> {
    sources
        .into_iter()
        .enumerate()
        .map(|(id, source)| build_segment(id, source, languages))
        .collect()
}

/// Add the results of a finished job. Earlier results stay registered so they
/// can be reopened during the same window session until they are removed.
pub(crate) fn register_batch(results: Vec<ResultSource>) {
    for result in results {
        let segments = build_all(result.segments, &result.languages);
        let available = segments.iter().any(|segment| !segment.words.is_empty());
        let identity = file_identity(&result.path);
        lock().insert(
            result.file_id,
            Entry { path: result.path, duration_ms: result.duration_ms, segments, available, identity },
        );
    }
}

/// Register a completed Live recording as a single text segment.
pub(crate) fn register_live(
    file_id: String,
    path: PathBuf,
    duration_ms: u64,
    text: String,
    words: Vec<WordInfo>,
) -> Result<(), String> {
    if file_id.is_empty() {
        return Err("Пустой идентификатор результата".into());
    }
    if path.as_os_str().is_empty() {
        return Err("Не указан источник воспроизведения".into());
    }
    let segment = live_segment(&text, duration_ms, &words);
    let identity = file_identity(&path);
    let available = !segment.words.is_empty();
    lock().insert(file_id, Entry { path, duration_ms, segments: vec![segment], available, identity });
    Ok(())
}

fn live_segment(text: &str, duration_ms: u64, words: &[WordInfo]) -> TranscriptSegment {
    let non_empty = words.iter().filter(|word| !word.word.trim().is_empty()).count();
    let mapped = map_words(text, words);
    let aligned = non_empty > 0 && mapped.len() == non_empty;
    if !aligned {
        return TranscriptSegment {
            id: 0, text: text.to_owned(), start_ms: 0, end_ms: duration_ms,
            speaker: None, language: None, words: Vec::new(),
        };
    }
    let first = mapped.first().expect("aligned words are not empty");
    let last = mapped.last().expect("aligned words are not empty");
    let (start_ms, end_ms) = if duration_ms > 0 {
        (first.start_ms.min(duration_ms), last.end_ms.min(duration_ms).max(first.start_ms.min(duration_ms)))
    } else {
        (first.start_ms, last.end_ms.max(first.start_ms))
    };
    TranscriptSegment {
        id: 0, text: text.to_owned(), start_ms, end_ms,
        speaker: None, language: None, words: mapped,
    }
}

pub fn source(file_id: &str) -> Option<Source> {
    lock().get(file_id).map(|entry| Source { path: entry.path.clone(), duration_ms: entry.duration_ms })
}

pub(crate) fn verified_source(file_id: &str) -> Result<Source, String> {
    verified_file(file_id).map(|(source, _)| source)
}

// Serve exactly the handle we checked, not a second open of a replaceable path.
pub(crate) fn verified_file(file_id: &str) -> Result<(Source, std::fs::File), String> {
    let (source, expected) = {
        let map = lock();
        let entry = map.get(file_id).ok_or(UNKNOWN_RESULT)?;
        (Source { path: entry.path.clone(), duration_ms: entry.duration_ms }, entry.identity.clone())
    };
    let mut file = std::fs::File::open(&source.path).map_err(|_| "Исходник недоступен: файл не найден или перемещён")?;
    let actual = identity_of(&mut file).ok_or(SOURCE_CHANGED)?;
    if expected.as_ref() != Some(&actual) { return Err(SOURCE_CHANGED.into()); }
    Ok((source, file))
}

pub fn rebind(file_id: &str, path: &Path) -> Result<(), String> {
    if file_id.is_empty() {
        return Err("Пустой идентификатор результата".into());
    }
    if !path.is_file() {
        return Err("Исходник недоступен: файл не найден или перемещён".into());
    }
    let identity = file_identity(path).ok_or("Не удалось прочитать выбранный файл")?;
    let mut map = lock();
    let entry = map.get_mut(file_id).ok_or(UNKNOWN_RESULT)?;
    if entry.identity.as_ref() != Some(&identity) {
        return Err(SOURCE_CHANGED.to_string());
    }
    entry.path = path.to_owned();
    Ok(())
}

pub fn remove(file_id: &str) -> bool {
    lock().remove(file_id).is_some()
}

#[tauri::command]
pub fn get_transcript_page(
    file_id: String,
    offset: Option<usize>,
    limit: Option<usize>,
) -> Result<TranscriptPage, String> {
    let map = lock();
    let entry = map.get(&file_id).ok_or_else(|| UNKNOWN_RESULT.to_string())?;
    let offset = offset.unwrap_or(0);
    let limit = limit.unwrap_or(DEFAULT_LIMIT).min(MAX_LIMIT);
    let total = entry.segments.len();
    let segments = if offset >= total || limit == 0 {
        Vec::new()
    } else {
        let end = total.min(offset.saturating_add(limit));
        entry.segments[offset..end].to_vec()
    };
    Ok(TranscriptPage {
        segments,
        total,
        duration_ms: entry.duration_ms,
        available: entry.available,
    })
}

#[cfg(test)]
pub(crate) static TEST_LOCK: Mutex<()> = Mutex::new(());

#[cfg(test)]
mod tests {
    use super::*;

    fn word(text: &str, start: f64, end: f64) -> WordInfo {
        WordInfo::new(text, start, end, 0.9, None)
    }

    fn result_source(id: &str, text: &str, start: f64, end: f64, speaker: Option<&str>, words: Vec<WordInfo>) -> ResultSource {
        ResultSource {
            file_id: id.into(),
            path: PathBuf::from("/tmp/audio.wav"),
            duration_ms: 3000,
            segments: vec![SegmentSource {
                text: text.into(),
                start_ms: seconds_to_ms(start),
                end_ms: seconds_to_ms(end),
                speaker: speaker.map(str::to_owned),
                words,
            }],
            languages: Vec::new(),
        }
    }

    #[test]
    fn maps_words_to_utf16_offsets_with_emoji_and_punctuation() {
        let text = "🎙 Да, да, в пять";
        let words = vec![word("Да,", 0.3, 0.51), word("да,", 0.95, 1.15), word("в", 2.1, 2.2), word("пять", 2.2, 2.5)];
        let mapped = map_words(text, &words);
        assert_eq!(mapped.len(), 4);
        let units: Vec<u16> = text.encode_utf16().collect();
        let slice = |w: &TranscriptWord| String::from_utf16_lossy(&units[w.from_utf16..w.to_utf16]);
        assert_eq!(slice(&mapped[0]), "Да,");
        assert_eq!(slice(&mapped[0]), "Да,");
        assert_eq!(mapped[0].from_utf16, 3);
        assert_eq!(mapped[0].to_utf16, 6);
        assert_eq!(slice(&mapped[1]), "да,");
        assert_eq!(mapped[1].start_ms, 950);
        assert_eq!(mapped[1].end_ms, 1150);
        assert_eq!(slice(&mapped[3]), "пять");
        assert!(mapped.iter().all(|w| w.origin == "asr"));
    }

    #[test]
    fn skips_rewritten_words_without_shifting_later_offsets() {
        let text = "пять рублей";
        let words = vec![word("5", 0.1, 0.2), word("рублей", 0.3, 0.5)];
        let mapped = map_words(text, &words);
        assert_eq!(mapped.len(), 1);
        assert_eq!((mapped[0].from_utf16, mapped[0].to_utf16), (5, 11));
        assert_eq!(mapped[0].start_ms, 300);
    }

    #[test]
    fn drops_words_with_invalid_times_but_keeps_offsets() {
        let text = "раз два три четыре пять";
        let words = vec![
            word("раз", f64::NAN, 0.1),
            word("два", -0.5, 0.2),
            word("три", 0.5, 0.5),
            word("четыре", 0.6, 0.4),
            word("пять", 0.5, 0.7),
        ];
        let mapped = map_words(text, &words);
        assert_eq!(mapped.len(), 1);
        assert_eq!((mapped[0].from_utf16, mapped[0].to_utf16), (19, 23));
        assert_eq!((mapped[0].start_ms, mapped[0].end_ms), (500, 700));
    }

    #[test]
    fn language_ranges_are_half_open() {
        let languages = vec![
            LanguageRange { start_ms: 0, end_ms: 900, code: "ru".into() },
            LanguageRange { start_ms: 900, end_ms: 2000, code: "en".into() },
        ];
        assert_eq!(language_at(&languages, 0).as_deref(), Some("ru"));
        assert_eq!(language_at(&languages, 899).as_deref(), Some("ru"));
        assert_eq!(language_at(&languages, 900).as_deref(), Some("en"));
        assert_eq!(language_at(&languages, 2000), None);
    }

    #[test]
    fn builds_segments_with_speakers_languages_and_available_flag() {
        let segments = build_all(
            vec![
                SegmentSource { text: "Да,".into(), start_ms: 300, end_ms: 510, speaker: Some("SPEAKER_2".into()), words: vec![word("Да,", 0.3, 0.51)] },
                SegmentSource { text: "да,".into(), start_ms: 950, end_ms: 1150, speaker: Some("SPEAKER_OVERLAP".into()), words: vec![word("да,", 0.95, 1.15)] },
            ],
            &[LanguageRange { start_ms: 0, end_ms: 900, code: "ru".into() }, LanguageRange { start_ms: 900, end_ms: 3000, code: "en".into() }],
        );
        assert_eq!(segments[0].id, 0);
        assert_eq!(segments[1].id, 1);
        assert_eq!(segments[0].speaker.as_deref(), Some("SPEAKER_2"));
        assert_eq!(segments[0].language.as_deref(), Some("ru"));
        assert_eq!(segments[1].language.as_deref(), Some("en"));
        let json = serde_json::to_value(&segments[0]).unwrap();
        assert_eq!(json["speaker"], "SPEAKER_2");
        assert_eq!(json["language"], "ru");
        assert_eq!(json["words"][0]["from_utf16"], 0);
        assert_eq!(json["words"][0]["to_utf16"], 3);
        assert_eq!(json["words"][0]["start_ms"], 300);
        assert_eq!(json["words"][0]["end_ms"], 510);
        assert_eq!(json["words"][0]["origin"], "asr");
        let no_speaker = build_all(vec![SegmentSource { text: "да".into(), start_ms: 0, end_ms: 10, speaker: None, words: vec![] }], &[]);
        let json = serde_json::to_value(&no_speaker[0]).unwrap();
        assert!(json.get("speaker").is_none());
        assert!(json.get("language").is_none());
    }

    #[test]
    fn pages_segments_with_default_and_clamped_limits() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let many: Vec<SegmentSource> = (0..620)
            .map(|index| SegmentSource { text: format!("слово {index}"), start_ms: index as u64, end_ms: index as u64 + 1, speaker: None, words: vec![] })
            .collect();
        register_batch(vec![ResultSource { file_id: "job-1-0".into(), path: PathBuf::from("/tmp/a.wav"), duration_ms: 4000, segments: many, languages: vec![] }]);

        let page = get_transcript_page("job-1-0".into(), None, None).unwrap();
        assert_eq!(page.total, 620);
        assert_eq!(page.segments.len(), 100);
        assert_eq!(page.segments[0].id, 0);
        assert_eq!(page.duration_ms, 4000);
        assert!(!page.available);

        let page = get_transcript_page("job-1-0".into(), Some(600), Some(1000)).unwrap();
        assert_eq!(page.segments.len(), 20);
        assert_eq!(page.segments[19].id, 619);

        let page = get_transcript_page("job-1-0".into(), Some(700), Some(10)).unwrap();
        assert!(page.segments.is_empty());
        assert_eq!(page.total, 620);

        assert!(get_transcript_page("missing".into(), None, None).is_err());
    }

    #[test]
    fn later_batches_keep_previous_results_and_live_entries() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        register_batch(vec![result_source("old-0", "один", 0.0, 1.0, None, vec![word("один", 0.0, 1.0)])]);
        assert!(register_live("live-s".into(), PathBuf::from("/tmp/live.wav"), 2000, "два".into(), vec![word("два", 0.5, 0.9)]).is_ok());
        register_batch(vec![result_source("new-0", "три", 0.0, 1.0, None, vec![word("три", 0.0, 1.0)])]);
        assert!(source("old-0").is_some());
        assert!(source("new-0").is_some());
        let live = source("live-s").unwrap();
        assert_eq!(live.path, PathBuf::from("/tmp/live.wav"));
        assert_eq!(live.duration_ms, 2000);
        let page = get_transcript_page("live-s".into(), None, None).unwrap();
        assert!(page.available);
        assert!(remove("live-s"));
        assert!(!remove("live-s"));
        assert!(source("live-s").is_none());
        assert!(remove("old-0"));
        assert!(remove("new-0"));
    }

    #[test]
    fn live_recording_requires_aligned_words_else_text_only() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        register_live("live-ok".into(), PathBuf::from("/tmp/l.wav"), 5000, "Да, да, в пять".into(), vec![word("Да,", 0.3, 0.51), word("да,", 0.95, 1.15)]).unwrap();
        let page = get_transcript_page("live-ok".into(), None, None).unwrap();
        assert!(page.available);
        assert_eq!(page.segments.len(), 1);
        assert_eq!(page.segments[0].start_ms, 300);
        assert_eq!(page.segments[0].end_ms, 1150);
        assert_eq!(page.segments[0].words.len(), 2);

        register_live("live-misaligned".into(), PathBuf::from("/tmp/l.wav"), 5000, "совсем другой текст".into(), vec![word("Да,", 0.3, 0.51)]).unwrap();
        let page = get_transcript_page("live-misaligned".into(), None, None).unwrap();
        assert!(!page.available);
        assert_eq!(page.segments.len(), 1);
        assert!(page.segments[0].words.is_empty());
        assert_eq!(page.segments[0].text, "совсем другой текст");
        assert_eq!(page.segments[0].end_ms, 5000);

        register_live("live-empty".into(), PathBuf::from("/tmp/l.wav"), 100, "".into(), vec![]).unwrap();
        assert!(!get_transcript_page("live-empty".into(), None, None).unwrap().available);
        assert!(register_live("".into(), PathBuf::from("/tmp/l.wav"), 0, String::new(), vec![]).is_err());
        remove("live-ok");
        remove("live-misaligned");
        remove("live-empty");
    }

    #[test]
    fn rebind_updates_existing_source_only() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = tempfile::tempdir().unwrap();
        let original = dir.path().join("original.wav");
        let moved = dir.path().join("moved.wav");
        std::fs::write(&original, b"wav").unwrap();
        let mut result = result_source("rebind-0", "текст", 0.0, 1.0, None, vec![]);
        result.path = original.clone();
        register_batch(vec![result]);
        std::fs::rename(original, &moved).unwrap();
        assert!(verified_source("rebind-0").is_err());
        assert!(rebind("rebind-0", &moved).is_ok());
        assert_eq!(verified_source("rebind-0").unwrap().path, moved);
        std::fs::write(&moved, b"new").unwrap();
        assert_eq!(verified_source("rebind-0").unwrap_err(), SOURCE_CHANGED);
        assert!(rebind("missing", &moved).is_err());
        assert!(rebind("rebind-0", &dir.path().join("absent.wav")).is_err());
        remove("rebind-0");
    }

    #[test]
    fn rebind_rejects_a_different_recording() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = tempfile::tempdir().unwrap();
        let original = dir.path().join("original.wav");
        let copy = dir.path().join("copy.wav");
        let other = dir.path().join("other.wav");
        std::fs::write(&original, b"recording body 12345").unwrap();
        std::fs::write(&copy, b"recording body 12345").unwrap();
        std::fs::write(&other, b"recording body 54321").unwrap();
        register_batch(vec![ResultSource {
            file_id: "identity-0".into(),
            path: original.clone(),
            duration_ms: 1000,
            segments: vec![SegmentSource { text: "текст".into(), start_ms: 0, end_ms: 1000, speaker: None, words: vec![] }],
            languages: vec![],
        }]);
        assert!(rebind("identity-0", &other).is_err());
        assert_eq!(source("identity-0").unwrap().path, original);
        assert!(rebind("identity-0", &copy).is_ok());
        assert_eq!(source("identity-0").unwrap().path, copy);
        remove("identity-0");
    }
}
