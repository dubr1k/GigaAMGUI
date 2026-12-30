//! Нативный TinyASR INT4, TinyLID и общая шкала времени для ASR и диаризации.
use std::path::Path;
use std::sync::atomic::AtomicBool;

use gigastt_core::inference::{TranscribeResult, WordInfo};
use serde::Serialize;
use tinyasr::{Event, Models, Session, Transcription, Word};

use crate::asr::check_cancelled;
use crate::asr_tinyasr_assets;
use crate::asr_tinyasr_language::{confident_language, unanimous_language, Language};

pub(crate) const RATE: usize = 16_000;
pub(crate) const WINDOW: usize = 60 * RATE;
pub(crate) const CONTEXT: usize = 2 * RATE;

#[derive(Clone, Debug, Serialize)]
pub(crate) struct LanguageSegment {
    pub(crate) start: f64,
    pub(crate) end: f64,
    pub(crate) language: &'static str,
}

struct Piece {
    language: Language,
    words: Vec<WordInfo>,
}

impl Piece {
    fn bounds(&self) -> (f64, f64) {
        (self.words[0].start, self.words.last().unwrap().end)
    }
    fn metadata(&self) -> LanguageSegment {
        let (start, end) = self.bounds();
        LanguageSegment {
            start,
            end,
            language: self.language.code(),
        }
    }
}

fn seconds(samples: u64) -> f64 {
    samples as f64 / RATE as f64
}

// Каждое слово принадлежит только одному окну (по середине интервала).
fn keep_words(
    words: Vec<Word>,
    offset: f64,
    left: f64,
    right: f64,
) -> Result<Vec<WordInfo>, String> {
    let mut kept = Vec::new();
    for word in words {
        let start = word.start as f64 + offset;
        let end = word.end as f64 + offset;
        if !start.is_finite() || !end.is_finite() || start > end {
            return Err("TinyASR вернул неверные тайм-коды".into());
        }
        if (left..right).contains(&((start + end) * 0.5)) && !word.text.trim().is_empty() {
            // TinyASR не выдаёт confidence; NaN преобразуется serde_json в null.
            kept.push(WordInfo::new(
                word.text,
                start.max(left),
                end.min(right),
                f32::NAN,
                None,
            ));
        }
    }
    Ok(kept)
}

fn audio_range(pcm: &[f32], offset: f64, left: f64, right: f64) -> (usize, usize) {
    let sample = |t: f64| (((t - offset) * RATE as f64).round() as usize).min(pcm.len());
    (sample(left), sample(right))
}

pub(crate) struct TinyAsr {
    asr: Models,
    lid: tinylid::Model,
}

impl TinyAsr {
    pub(crate) fn load(path: &Path, language: Language, cancelled: &AtomicBool) -> Result<Self, String> {
        let [asr, vad, lid] = asr_tinyasr_assets::load_bytes(path, language, cancelled)?;
        if tinyasr::version() != 10 {
            return Err("Несовместимая версия TinyASR".into());
        }
        let mut asr = Models::load(tinyasr::Files {
            asr: &asr,
            vad: &vad,
        })
        .map_err(|e| format!("Не удалось загрузить TinyASR: {e}"))?;
        let mut languages = asr.langs();
        languages.sort_unstable();
        if (language == Language::Auto && languages != ["en", "ru", "uk"]) || !languages.contains(&language.decoder()) {
            return Err("TinyASR: неверный набор языков".into());
        }
        asr.set_threads(
            std::thread::available_parallelism()
                .map(|n| n.get().min(4))
                .unwrap_or(1),
        );
        check_cancelled(cancelled)?;
        let lid = tinylid::Model::from_bytes(&lid)
            .map_err(|e| format!("Не удалось загрузить TinyLID: {e}"))?;
        if !Language::Auto
            .candidates()
            .iter()
            .all(|code| lid.languages().iter().any(|l| l.as_str() == *code))
        {
            return Err("TinyLID: отсутствуют RU/EN/UK".into());
        }
        check_cancelled(cancelled)?;
        Ok(Self { asr, lid })
    }

    fn identify(&self, pcm: &[f32]) -> Option<Language> {
        if pcm.len() < RATE / 2 {
            return None;
        }
        let scores = self.lid.predict(pcm, tinylid::Mode::Fast);
        confident_language(self.lid.languages(), &scores)
    }

    fn decode(
        &self,
        pcm: &[f32],
        language: Language,
        offset: f64,
        left: f64,
        right: f64,
        cancelled: &AtomicBool,
    ) -> Result<Vec<Piece>, String> {
        check_cancelled(cancelled)?;
        if pcm.is_empty() {
            return Ok(Vec::new());
        }
        let selected = match language {
            Language::Auto => self.identify(pcm).unwrap_or(Language::Ru),
            manual => manual,
        };
        let mut decoder = Transcription::new(&self.asr, selected.decoder(), tinyasr::DEFAULT_BEAM)?;
        // pcm уже ограничен окном с контекстом.
        decoder.push(pcm);
        decoder.finish();
        let mut result = Vec::new();
        loop {
            check_cancelled(cancelled)?;
            let Some(words) = decoder.next() else { break };
            let words = keep_words(words, offset, left, right)?;
            if !words.is_empty() {
                result.push(Piece {
                    language: selected,
                    words,
                });
            }
        }
        Ok(result)
    }

    fn identify_piece(&self, pcm: &[f32], offset: f64, piece: &Piece) -> Option<Language> {
        let (mut left, mut right) = piece.bounds();
        if right - left < 2.0 {
            let center = (left + right) / 2.0;
            left = center - 2.0;
            right = center + 2.0;
        }
        let (start, end) = audio_range(pcm, offset, left, right);
        self.identify(&pcm[start..end])
    }

    fn correct_piece(
        &self,
        pcm: &[f32],
        offset: f64,
        piece: Piece,
        language: Option<Language>,
        previous_end: f64,
        cancelled: &AtomicBool,
    ) -> Result<Vec<Piece>, String> {
        let Some(language) = language.filter(|l| *l != piece.language) else {
            return Ok(vec![piece]);
        };
        let (left, right) = piece.bounds();
        let (start, end) = audio_range(pcm, offset, left - 0.5, right + 0.5);
        let replacement = self.decode(
            &pcm[start..end],
            language,
            offset + seconds(start as u64),
            // В другом алфавите первый токен может начаться раньше. Ограничиваем
            // запас предыдущей репликой и границей обрабатываемого окна.
            (left - 0.5).max(previous_end),
            right,
            cancelled,
        )?;
        Ok(if replacement.is_empty() {
            vec![piece]
        } else {
            replacement
        })
    }

    fn recognize(
        &self,
        pcm: &[f32],
        language: Language,
        offset: f64,
        left: f64,
        right: f64,
        cancelled: &AtomicBool,
    ) -> Result<Vec<Piece>, String> {
        let decoded = self.decode(pcm, language, offset, left, right, cancelled)?;
        if language != Language::Auto || decoded.is_empty() {
            return Ok(decoded);
        }
        let estimates: Vec<_> = decoded
            .iter()
            .map(|piece| {
                check_cancelled(cancelled)?;
                Ok(self.identify_piece(pcm, offset, piece))
            })
            .collect::<Result<_, String>>()?;
        if let Some(language) =
            unanimous_language(decoded.iter().map(|piece| piece.language), &estimates)
        {
            if decoded.iter().any(|piece| piece.language != language) {
                let corrected = self.decode(pcm, language, offset, left, right, cancelled)?;
                if !corrected.is_empty() {
                    return Ok(corrected);
                }
            }
            return Ok(decoded);
        }
        let mut result = Vec::new();
        for (piece, estimate) in decoded.into_iter().zip(estimates) {
            check_cancelled(cancelled)?;
            let previous_end = result.last().map_or(left, |p: &Piece| p.bounds().1);
            result.extend(self.correct_piece(pcm, offset, piece, estimate, previous_end, cancelled)?);
        }
        Ok(result)
    }

    pub(crate) fn append_window(
        &self,
        pcm: &[f32],
        language: Language,
        offset: u64,
        start: u64,
        end: u64,
        cancelled: &AtomicBool,
        result: &mut TranscribeResult,
        languages: &mut Vec<LanguageSegment>,
    ) -> Result<(), String> {
        for piece in self.recognize(
            pcm,
            language,
            seconds(offset),
            seconds(start),
            seconds(end),
            cancelled,
        )? {
            languages.push(piece.metadata());
            for word in piece.words {
                if !result.text.is_empty() {
                    result.text.push(' ');
                }
                result.text.push_str(&word.word);
                result.words.push(word);
            }
        }
        Ok(())
    }

    pub(crate) fn stream(&self, language: Language) -> TinyStream<'_> {
        let session = Session::new(
            &self.asr,
            language.decoder(),
            tinyasr::Options::default(),
        ).expect("model languages are validated");
        let current = if language == Language::Auto { Language::Ru } else { language };
        TinyStream {
            backend: self,
            language,
            current,
            session,
            recent: Vec::new(),
            offset: 0,
            session_start: 0,
            previous_end: 0.0,
            has_text: false,
        }
    }
}

/// Буферизация ровно одного окна и контекста следующего окна. Состояние
/// принадлежит файлу, а не модели; длинная запись не загружается в память.
pub(crate) struct WindowedFile<'a> {
    recognizer: &'a TinyAsr,
    language: Language,
    received: u64,
    previous: Option<(u64, Vec<f32>)>,
    preceding: Vec<f32>,
    result: TranscribeResult,
    languages: Vec<LanguageSegment>,
}

impl<'a> WindowedFile<'a> {
    pub(crate) fn new(recognizer: &'a TinyAsr, language: Language, total_samples: u64) -> Self {
        Self {
            recognizer,
            language,
            received: 0,
            previous: None,
            preceding: Vec::new(),
            result: TranscribeResult {
                text: String::new(),
                words: Vec::new(),
                duration_s: seconds(total_samples),
                confidence: None,
            },
            languages: Vec::new(),
        }
    }

    fn process(
        &mut self,
        start: u64,
        window: &[f32],
        right: &[f32],
        cancelled: &AtomicBool,
    ) -> Result<u64, String> {
        let mut pcm = Vec::with_capacity(self.preceding.len() + window.len() + right.len());
        pcm.extend_from_slice(&self.preceding);
        pcm.extend_from_slice(window);
        pcm.extend_from_slice(right);
        let end = start + window.len() as u64;
        self.recognizer.append_window(
            &pcm,
            self.language,
            start - self.preceding.len() as u64,
            start,
            end,
            cancelled,
            &mut self.result,
            &mut self.languages,
        )?;
        Ok(end)
    }

    pub(crate) fn push(
        &mut self,
        start: u64,
        chunk: &[f32],
        cancelled: &AtomicBool,
    ) -> Result<Option<u64>, String> {
        check_cancelled(cancelled)?;
        if start != self.received || chunk.is_empty() || chunk.len() > WINDOW {
            return Err("Непоследовательная временная шкала аудио".into());
        }
        self.received = self
            .received
            .checked_add(chunk.len() as u64)
            .ok_or("Слишком длинное аудио")?;
        let mut processed = None;
        if let Some((previous_start, window)) = self.previous.take() {
            if window.len() != WINDOW {
                return Err("Неполное промежуточное окно TinyASR".into());
            }
            processed = Some(self.process(
                previous_start,
                &window,
                &chunk[..chunk.len().min(CONTEXT)],
                cancelled,
            )?);
            self.preceding = window[window.len().saturating_sub(CONTEXT)..].to_vec();
        }
        self.previous = Some((start, chunk.to_vec()));
        Ok(processed)
    }

    pub(crate) fn finish(
        mut self,
        total_samples: u64,
        cancelled: &AtomicBool,
    ) -> Result<(TranscribeResult, Vec<LanguageSegment>), String> {
        if self.received != total_samples {
            return Err("Неполное временное аудио".into());
        }
        if let Some((start, window)) = self.previous.take() {
            self.process(start, &window, &[], cancelled)?;
        }
        check_cancelled(cancelled)?;
        Ok((self.result, self.languages))
    }
}

pub(crate) struct TinyUpdate {
    pub(crate) text: String,
    pub(crate) partial: Option<String>,
    pub(crate) words: Vec<WordInfo>,
    pub(crate) languages: Vec<LanguageSegment>,
}

pub(crate) struct TinyStream<'a> {
    backend: &'a TinyAsr,
    language: Language,
    current: Language,
    session: Session<'a>,
    recent: Vec<f32>,
    offset: u64,
    session_start: u64,
    previous_end: f64,
    has_text: bool,
}

impl TinyStream<'_> {
    pub(crate) fn push(
        &mut self,
        pcm: &[f32],
        cancelled: &AtomicBool,
    ) -> Result<TinyUpdate, String> {
        check_cancelled(cancelled)?;
        self.recent.extend_from_slice(pcm);
        // Ограниченное окно для финальной проверки языка реплик.
        let drop = self.recent.len().saturating_sub(45 * RATE);
        if drop != 0 {
            self.recent.drain(..drop);
            self.offset += drop as u64;
        }
        let events = self.session.push(pcm);
        self.apply(events, cancelled)
    }

    pub(crate) fn finish(&mut self, cancelled: &AtomicBool) -> Result<TinyUpdate, String> {
        check_cancelled(cancelled)?;
        let events = self.session.finish();
        self.apply(events, cancelled)
    }

    /// Когда WASAPI не присылает кадры тишины, закрываем реплику и создаём
    /// новую сессию с абсолютным смещением, не добавляя фиктивное аудио.
    pub(crate) fn flush_idle(&mut self, cancelled: &AtomicBool) -> Result<TinyUpdate, String> {
        let update = self.finish(cancelled)?;
        let next_start = self
            .offset
            .checked_add(self.recent.len() as u64)
            .ok_or("Слишком длинная запись Live")?;
        self.session = Session::new(
            &self.backend.asr,
            self.current.decoder(),
            tinyasr::Options::default(),
        )?;
        self.session_start = next_start;
        self.offset = next_start;
        self.recent.clear();
        Ok(update)
    }

    fn apply(&mut self, events: Vec<Event>, cancelled: &AtomicBool) -> Result<TinyUpdate, String> {
        let mut update = TinyUpdate {
            text: String::new(),
            partial: None,
            words: Vec::new(),
            languages: Vec::new(),
        };
        let offset = seconds(self.offset);
        let end = offset + seconds(self.recent.len() as u64);
        for event in events {
            check_cancelled(cancelled)?;
            match event {
                Event::Partial { open, tail } => {
                    update.partial = Some(
                        open.into_iter()
                            .chain(tail)
                            .map(|w| w.text)
                            .collect::<Vec<_>>()
                            .join(" "),
                    );
                }
                Event::Commit(words) => {
                    let start = seconds(self.session_start);
                    let words = keep_words(words, start, start, end)?;
                    if words.is_empty() {
                        continue;
                    }
                    let piece = Piece {
                        language: self.current,
                        words,
                    };
                    let estimate = if self.language == Language::Auto && piece.bounds().0 >= offset
                    {
                        self.backend.identify_piece(&self.recent, offset, &piece)
                    } else {
                        None
                    };
                    for piece in self.backend.correct_piece(
                        &self.recent,
                        offset,
                        piece,
                        estimate,
                        self.previous_end.max(start),
                        cancelled,
                    )? {
                        self.previous_end = piece.bounds().1;
                        update.languages.push(piece.metadata());
                        for word in piece.words {
                            if self.has_text {
                                update.text.push(' ');
                            }
                            self.has_text = true;
                            update.text.push_str(&word.word);
                            update.words.push(word);
                        }
                    }
                    update.partial = Some(String::new());
                }
                // TinyPAR не загружается, Replace для этой модели не используется.
                Event::Eou { .. } | Event::Replace(_) => {}
            }
        }
        Ok(update)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn overlap_ownership_has_no_duplicates() {
        let words = vec![
            Word {
                text: "один".into(),
                start: 1.5,
                end: 2.0,
                join: false,
            },
            Word {
                text: "два".into(),
                start: 1.75,
                end: 2.25,
                join: false,
            },
            Word {
                text: "три".into(),
                start: 2.0,
                end: 2.5,
                join: false,
            },
        ];
        let first = keep_words(words.clone(), 58.0, 0.0, 60.0).unwrap();
        let second = keep_words(words, 58.0, 60.0, 120.0).unwrap();
        assert_eq!(first.len(), 1);
        assert_eq!(second.len(), 2);
        assert_eq!(second[0].start, 60.0);
    }
}
