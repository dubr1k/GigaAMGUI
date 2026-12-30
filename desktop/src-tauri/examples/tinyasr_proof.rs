//! Выполняет настоящий CPU inference теми же нативными модулями, что Liquid.

#[cfg(any(target_os = "linux", target_os = "windows"))]
#[path = "../src/model_progress.rs"]
mod model_progress;
#[cfg(any(target_os = "linux", target_os = "windows"))]
#[path = "../src/asr_tinyasr.rs"]
mod asr_tinyasr;
#[cfg(any(target_os = "linux", target_os = "windows"))]
#[path = "../src/asr_tinyasr_assets.rs"]
mod asr_tinyasr_assets;
#[cfg(any(target_os = "linux", target_os = "windows"))]
#[path = "../src/asr_tinyasr_language.rs"]
mod asr_tinyasr_language;

#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr {
    use std::sync::atomic::{AtomicBool, Ordering};

    #[allow(unused_imports)]
    pub(crate) use crate::model_progress::ModelProgress;

    pub(crate) fn check_cancelled(cancelled: &AtomicBool) -> Result<(), String> {
        if cancelled.load(Ordering::Relaxed) {
            Err("Задание отменено".into())
        } else {
            Ok(())
        }
    }
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
fn main() -> Result<(), Box<dyn std::error::Error>> {
    use asr_tinyasr::{LanguageSegment, TinyAsr, WindowedFile, WINDOW};
    use asr_tinyasr_language::Language;
    use std::path::Path;
    use std::sync::atomic::AtomicBool;

    fn verify(
        text: &str,
        languages: &[LanguageSegment],
        expected: &[&str],
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut codes = Vec::new();
        let value = serde_json::to_value(languages)?;
        for segment in value.as_array().ok_or("expected language metadata")? {
            let code = segment["language"].as_str().ok_or("missing language")?;
            if codes.last() != Some(&code) {
                codes.push(code);
            }
        }
        if codes != expected {
            return Err(format!("Expected {expected:?}, recognized languages {codes:?}").into());
        }
        let normalized = text.to_lowercase();
        for code in expected {
            let marker = match *code {
                "ru" => "звонок",
                "en" => "satellite",
                "uk" => "ініціативу",
                _ => return Err("unexpected language".into()),
            };
            if normalized.matches(marker).count() != 1 {
                return Err(format!("Missing or duplicate {code} speech marker: {text}").into());
            }
        }
        Ok(())
    }

    let mut args = std::env::args_os().skip(1);
    let model_dir = args
        .next()
        .ok_or("expected model directory and fixture directory")?;
    let fixture_dir = args
        .next()
        .ok_or("expected model directory and fixture directory")?;
    let cancelled = AtomicBool::new(false);
    let model_dir = Path::new(&model_dir);
    tauri::async_runtime::block_on(asr_tinyasr_assets::ensure(model_dir, Language::Auto, &cancelled, |progress| {
        if let asr::ModelProgress::Download { bytes_done, bytes_total } = progress {
            println!("Downloading pinned TinyASR/TinyLID assets: {bytes_done}/{bytes_total}");
        }
    }))?;
    let model = TinyAsr::load(model_dir, Language::Auto, &cancelled)?;
    let fixture_dir = Path::new(&fixture_dir);
    let cases: [(&str, Language, &[&str]); 8] = [
        ("ru", Language::Ru, &["ru"]),
        ("en", Language::En, &["en"]),
        ("uk", Language::Uk, &["uk"]),
        ("ru", Language::Auto, &["ru"]),
        ("en", Language::Auto, &["en"]),
        ("uk", Language::Auto, &["uk"]),
        ("mixed", Language::Auto, &["ru", "en", "uk"]),
        ("long", Language::Auto, &["ru", "en", "uk"]),
    ];
    for (name, language, expected) in cases {
        let mut wav = hound::WavReader::open(fixture_dir.join(format!("{name}.wav")))?;
        let spec = wav.spec();
        if (spec.sample_rate, spec.channels, spec.bits_per_sample) != (16_000, 1, 16) {
            return Err("fixture must be 16 kHz mono PCM16".into());
        }
        let pcm = wav
            .samples::<i16>()
            .map(|value| value.map(|sample| sample as f32 / 32768.0))
            .collect::<Result<Vec<_>, _>>()?;
        let mut recognition = WindowedFile::new(&model, language, pcm.len() as u64);
        for (index, chunk) in pcm.chunks(WINDOW).enumerate() {
            recognition.push((index * WINDOW) as u64, chunk, &cancelled)?;
        }
        let (result, languages) = recognition.finish(pcm.len() as u64, &cancelled)?;
        verify(&result.text, &languages, expected)?;
        if result
            .words
            .windows(2)
            .any(|pair| pair[0].start > pair[1].start)
        {
            return Err("non-monotonic file timestamps".into());
        }
        if name == "long" {
            let json = serde_json::to_value(&languages)?;
            let start = json
                .as_array()
                .unwrap()
                .iter()
                .find(|segment| segment["language"] == "en")
                .and_then(|segment| segment["start"].as_f64())
                .ok_or("missing English segment in long audio")?;
            if start < 60.0 {
                return Err("long audio timestamp restarted at the second window".into());
            }
        }
        println!("PASS TinyASR file {name}/{language:?}: {}", result.text);
        if name == "long" {
            continue;
        }
        let mut stream = model.stream(language);
        let mut text = String::new();
        let mut languages = Vec::new();
        for chunk in pcm.chunks(1600) {
            let update = stream.push(chunk, &cancelled)?;
            text.push_str(&update.text);
            languages.extend(update.languages);
        }
        let update = stream.finish(&cancelled)?;
        text.push_str(&update.text);
        languages.extend(update.languages);
        verify(&text, &languages, expected)?;
        println!("PASS TinyASR streaming {name}/{language:?}: {text}");
    }
    // Реальный idle flush без добавления отсчётов: новая реплика должна
    // продолжать абсолютную шкалу, а не начинаться с нулевого тайм-кода.
    let mut stream = model.stream(Language::Auto);
    let mut text = String::new();
    let mut languages = Vec::new();
    let mut prior_samples = 0u64;
    for code in ["ru", "en"] {
        let mut wav = hound::WavReader::open(fixture_dir.join(format!("{code}.wav")))?;
        let pcm = wav
            .samples::<i16>()
            .map(|value| value.map(|sample| sample as f32 / 32768.0))
            .collect::<Result<Vec<_>, _>>()?;
        let mut current_words = Vec::new();
        for chunk in pcm.chunks(1600) {
            let update = stream.push(chunk, &cancelled)?;
            text.push_str(&update.text);
            languages.extend(update.languages);
            current_words.extend(update.words);
        }
        let update = stream.flush_idle(&cancelled)?;
        text.push_str(&update.text);
        languages.extend(update.languages);
        current_words.extend(update.words);
        if current_words.is_empty() || current_words[0].start < prior_samples as f64 / 16_000.0 {
            return Err("Live idle/resume reset the absolute timestamps".into());
        }
        prior_samples += pcm.len() as u64;
    }
    verify(&text, &languages, &["ru", "en"])?;
    println!("PASS TinyASR streaming idle flush/resume: {text}");
    Ok(())
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn main() {
    eprintln!("TinyASR native Rust Liquid is built for Windows and Linux");
    std::process::exit(1);
}
