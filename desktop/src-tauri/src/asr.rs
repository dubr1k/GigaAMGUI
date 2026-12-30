use std::ffi::OsString;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use gigastt_core::error::GigasttError;
use gigastt_core::export::{self, ExportFormat, RenderOpts, Segment};
use gigastt_core::inference::{audio, DiarizationOutcome, Engine, TranscribeRequest, TranscribeResult, TranscribeSource, WordInfo};
use gigastt_core::model::{self, ModelVariant};
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, State};

#[cfg(any(target_os = "linux", target_os = "windows"))]
use crate::asr_zapformer::ZapformerModel;
use crate::asr_tinyasr_language::{Language, MODEL_ID as TINYASR_ID};
#[cfg(any(target_os = "linux", target_os = "windows"))]
use crate::{asr_tinyasr::{LanguageSegment, TinyAsr}, asr_tinyasr_assets};
#[cfg(any(target_os = "linux", target_os = "windows"))]
use crate::{asr_zapformer_assets, asr_zapformer_stream::ZapformerStream};

#[path = "asr_podcast.rs"]
mod podcast;

#[path = "model_progress.rs"]
mod model_progress;
#[allow(unused_imports)]
pub(crate) use model_progress::ModelProgress;

#[cfg(any(target_os = "linux", target_os = "windows"))]
#[path = "asr_community_assets.rs"]
mod community_assets;

#[cfg(any(target_os = "linux", target_os = "windows"))]
#[path = "asr_long.rs"]
mod long_diarization;
#[cfg(any(target_os = "linux", target_os = "windows"))]
pub(crate) use long_diarization::LiveResampler;

const MODELS: [(&str, &str, ModelVariant); 3] = [
    ("v3_e2e_rnnt", "GigaAM v3 e2e RNNT", ModelVariant::E2eRnnt),
    ("multilingual_ctc", "GigaAM Multilingual CTC (220M)", ModelVariant::MlCtc),
    ("multilingual_large_ctc", "GigaAM Multilingual Large CTC (600M)", ModelVariant::MlCtcLarge),
];

#[derive(Clone, Copy)]
enum SelectedModel {
    Core(ModelVariant),
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    Zapformer(ZapformerModel),
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    TinyAsr,
}

#[derive(Default)]
pub struct AsrState {
    active: Arc<Mutex<Option<ActiveJob>>>,
    engine: Arc<Mutex<Option<CachedEngine>>>,
}

impl AsrState {
    pub(crate) fn busy(&self) -> bool {
        self.active.lock().map_or(true, |job| job.is_some())
    }
}

struct ActiveJob {
    id: String,
    cancelled: Arc<AtomicBool>,
}

struct CachedEngine {
    directory: String,
    variant: ModelVariant,
    engine: Arc<Engine>,
}

struct JobGuard {
    active: Arc<Mutex<Option<ActiveJob>>>,
    cancelled: Arc<AtomicBool>,
}

pub(crate) struct LiveAsrJob {
    guard: JobGuard,
    job_id: String,
    cache: Arc<Mutex<Option<CachedEngine>>>,
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    zapformer_bundle: Mutex<Option<(ZapformerModel, PathBuf)>>,
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    tinyasr_bundle: Mutex<Option<PathBuf>>,
}

impl LiveAsrJob {
    pub(crate) fn cancelled(&self) -> Arc<AtomicBool> {
        self.guard.cancelled.clone()
    }

    pub(crate) async fn prepare(&self, app: &AppHandle, model_name: &str, _language: Language) -> Result<(), String> {
        let (model_id, model) = find_model(model_name)?;
        let model_dir = models_dir(app)?.join(model_id);
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if matches!(model, SelectedModel::TinyAsr) {
            let mut emitter = ModelProgressEmitter::new(app, &self.job_id, None, "downloading_model", "Скачивание модели");
            let bundle = asr_tinyasr_assets::ensure(&tinyasr_dir(app)?, _language, &self.guard.cancelled, |progress| emitter.emit(progress)).await?;
            check_cancelled(&self.guard.cancelled)?;
            *self.tinyasr_bundle.lock().map_err(|_| "Не удалось сохранить путь модели".to_string())? = Some(bundle);
            return Ok(());
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if let SelectedModel::Zapformer(model) = model {
            let mut emitter = ModelProgressEmitter::new(app, &self.job_id, None, "downloading_model", "Скачивание модели");
            let bundle = asr_zapformer_assets::ensure(&model_dir, model, &self.guard.cancelled, |progress| emitter.emit(progress)).await?;
            check_cancelled(&self.guard.cancelled)?;
            *self.zapformer_bundle.lock().map_err(|_| "Не удалось сохранить путь модели".to_string())? = Some((model, bundle));
            return Ok(());
        }
        let SelectedModel::Core(variant) = model else {
            return Err("Неподдерживаемая модель Live".into());
        };
        let model_dir = model_dir.to_str().ok_or_else(|| "Путь к каталогу модели не поддерживается".to_string())?;
        prepare_core(app, &self.job_id, variant, model_dir, &self.guard.cancelled).await
    }

    pub(crate) fn engine(&self, app: &AppHandle, name: &str) -> Result<Arc<Engine>, String> {
        check_cancelled(&self.guard.cancelled)?;
        let (model_id, selected) = find_model(name)?;
        let SelectedModel::Core(variant) = selected else {
            return Err("Этой модели нужна отдельная потоковая сессия".into());
        };
        let model_dir = models_dir(app)?.join(model_id);
        if !model::is_usable_present(variant, &model_dir) {
            return Err("Модель для Live не установлена; сначала подготовьте её в пакетном режиме".into());
        }
        let has_speaker_file = model_dir.join(model::SPEAKER_MODEL_FILE).is_file();
        let model_dir = model_dir.to_str().ok_or_else(|| "Путь к каталогу модели не поддерживается".to_string())?;
        let engine = get_engine(app, &self.job_id, variant, has_speaker_file, model_dir, &self.cache, &self.guard.cancelled)?;
        check_cancelled(&self.guard.cancelled)?;
        Ok(engine)
    }

    #[cfg(any(target_os = "linux", target_os = "windows"))]
    pub(crate) fn tinyasr_model(&self, name: &str, language: Language) -> Result<Option<TinyAsr>, String> {
        let (_, model) = find_model(name)?;
        if !matches!(model, SelectedModel::TinyAsr) { return Ok(None); }
        let directory = self.tinyasr_bundle.lock().map_err(|_| "Не удалось открыть путь модели".to_string())?
            .clone().ok_or_else(|| "Модель TinyASR не подготовлена для Live".to_string())?;
        drop(self.cache.lock().map_err(|_| "Не удалось открыть кэш модели".to_string())?.take());
        TinyAsr::load(&directory, language, &self.guard.cancelled).map(Some)
    }

    #[cfg(any(target_os = "linux", target_os = "windows"))]
    pub(crate) fn zapformer_stream(&self, _app: &AppHandle, name: &str) -> Result<Option<ZapformerStream>, String> {
        let (_, model) = find_model(name)?;
        let SelectedModel::Zapformer(model) = model else { return Ok(None) };
        let directory = self.zapformer_bundle.lock().map_err(|_| "Не удалось открыть путь модели".to_string())?
            .as_ref().filter(|(prepared, _)| *prepared == model).map(|(_, directory)| directory.clone())
            .ok_or_else(|| "Модель не подготовлена для Live".to_string())?;
        drop(self.cache.lock().map_err(|_| "Не удалось открыть кэш модели".to_string())?.take());
        let threads = thread::available_parallelism().map(|n| n.get().min(4)).unwrap_or(1);
        Ok(Some(ZapformerStream::load(&directory, &directory, model, threads, &self.guard.cancelled)?))
    }
}

impl Drop for JobGuard {
    fn drop(&mut self) {
        let mut active = self.active.lock().unwrap_or_else(|err| err.into_inner());
        if active.as_ref().is_some_and(|job| Arc::ptr_eq(&job.cancelled, &self.cancelled)) {
            *active = None;
        }
    }
}

#[derive(Serialize)]
pub struct ModelInfo {
    id: &'static str,
    label: &'static str,
    installed: bool,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    installed_languages: Vec<&'static str>,
}

#[derive(Deserialize)]
pub struct JobRequest {
    job_id: String,
    inputs: Vec<String>,
    model: String,
    #[serde(default)]
    language: Option<String>,
    output_dir: String,
    formats: Vec<String>,
    #[serde(default)]
    podcast: bool,
    #[serde(default)]
    diarization: bool,
    #[serde(default)]
    diarization_model: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum DiarizationModel {
    Wespeaker,
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    Community,
}

impl DiarizationModel {
    fn is_community(self) -> bool {
        match self {
            Self::Wespeaker => false,
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            Self::Community => true,
        }
    }
}

#[tauri::command]
pub fn available_diarization_models() -> &'static [&'static str] {
    if cfg!(any(target_os = "linux", target_os = "windows")) {
        &["pyannote-community", "wespeaker_resnet34"]
    } else {
        &["wespeaker_resnet34"]
    }
}

#[tauri::command]
pub fn default_diarization_model() -> &'static str {
    available_diarization_models()[0]
}

struct ValidatedRequest {
    job_id: String,
    inputs: Vec<String>,
    variant: SelectedModel,
    model_id: &'static str,
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    language: Language,
    output_dir: PathBuf,
    formats: Vec<ExportFormat>,
    podcast: bool,
    diarization: bool,
    diarization_model: DiarizationModel,
}

#[derive(Serialize)]
pub struct JobResult {
    files: Vec<FileResult>,
}

#[derive(Serialize)]
struct FileResult {
    input_path: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    tracks: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    file_id: Option<String>,
    transcript: String,
    outputs: Vec<OutputFile>,
    #[serde(skip_serializing_if = "Option::is_none")]
    segments: Option<ResultSegments>,
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    #[serde(skip_serializing_if = "Option::is_none")]
    language_segments: Option<Vec<LanguageSegment>>,
}

#[derive(Serialize)]
#[serde(untagged)]
enum ResultSegments {
    Regular(Vec<Segment>),
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    Long(Vec<long_diarization::TaggedSegment>),
}

enum ProcessedFile {
    Regular {
        transcription: TranscribeResult,
        segments: Option<Vec<Segment>>,
        diarized_text: Option<String>,
    },
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    Long(long_diarization::LongResult),
}

#[derive(Serialize)]
struct OutputFile {
    format: String,
    path: String,
}

#[derive(Clone, Serialize)]
struct Progress {
    job_id: String,
    stage: &'static str,
    percent: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    input_path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    message: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    bytes_done: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    bytes_total: Option<u64>,
}

fn emit_progress(app: &AppHandle, job_id: &str, stage: &'static str, percent: Option<f64>, input: Option<&str>, message: Option<&str>) {
    emit_progress_bytes(app, job_id, stage, percent, input, message, None);
}

fn emit_progress_bytes(app: &AppHandle, job_id: &str, stage: &'static str, percent: Option<f64>, input: Option<&str>, message: Option<&str>, bytes: Option<(u64, u64)>) {
    let _ = app.emit("transcription-progress", Progress {
        job_id: job_id.to_owned(),
        stage,
        percent,
        input_path: input.map(str::to_owned),
        message: message.map(str::to_owned),
        bytes_done: bytes.map(|(done, _)| done),
        bytes_total: bytes.map(|(_, total)| total),
    });
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
const PROGRESS_INTERVAL: Duration = Duration::from_millis(100);

#[cfg(any(target_os = "linux", target_os = "windows"))]
pub(crate) struct ModelProgressEmitter<'a> {
    app: &'a AppHandle,
    job_id: &'a str,
    input: Option<&'a str>,
    download_stage: &'static str,
    download_label: &'static str,
    last: Option<(std::time::Instant, &'static str)>,
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
impl<'a> ModelProgressEmitter<'a> {
    pub(crate) fn new(app: &'a AppHandle, job_id: &'a str, input: Option<&'a str>, download_stage: &'static str, download_label: &'static str) -> Self {
        Self { app, job_id, input, download_stage, download_label, last: None }
    }

    pub(crate) fn emit(&mut self, progress: ModelProgress) {
        let (stage, label, done, total) = match progress {
            ModelProgress::Download { bytes_done, bytes_total } => (self.download_stage, self.download_label, bytes_done, bytes_total),
            ModelProgress::Verify { bytes_done, bytes_total } => ("verifying_model", "Проверка SHA-256", bytes_done, bytes_total),
        };
        let now = std::time::Instant::now();
        let complete = total > 0 && done >= total;
        let due = match self.last {
            None => true,
            Some((_, last_stage)) => last_stage != stage || complete || now.duration_since(self.last.unwrap().0) >= PROGRESS_INTERVAL,
        };
        if !due { return; }
        self.last = Some((now, stage));
        let percent = (total > 0).then(|| done.min(total) as f64 / total as f64 * 100.0);
        let message = if total > 0 {
            format!("{label}: {:.1} из {:.1} МиБ ({:.0}%)", done as f64 / 1_048_576.0, total as f64 / 1_048_576.0, percent.unwrap_or(0.0))
        } else {
            format!("{label}: {:.1} МиБ", done as f64 / 1_048_576.0)
        };
        emit_progress_bytes(self.app, self.job_id, stage, percent, self.input, Some(&message), Some((done, total)));
    }
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
fn tinyasr_dir(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(crate::model_storage::locate(app)?
        .shared
        .join("tinyasr")
        .join(asr_tinyasr_assets::REVISION))
}

fn models_dir(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(crate::model_storage::locate(app)?.directory)
}

#[derive(Serialize)]
pub struct ModelStorage {
    directory: PathBuf,
    shared: PathBuf,
    managed: bool,
    community: Option<bool>,
}

#[tauri::command]
pub async fn model_storage(
    app: AppHandle,
    state: State<'_, AsrState>,
    choose: bool,
) -> Result<ModelStorage, String> {
    if choose {
        let _guard = begin_job(&state, "model-storage")?;
        crate::updater::ensure_running(&app)?;
        if crate::model_storage::choose(&app).await? {
            state
                .engine
                .lock()
                .map_err(|_| "Не удалось освободить модель")?
                .take();
        }
    }
    let location = crate::model_storage::locate(&app)?;
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    let community = Some(
        long_diarization::check_community_bundle(&location.directory.join("pyannote-community"))
            .is_ok(),
    );
    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    let community = None;
    Ok(ModelStorage {
        directory: location.directory,
        shared: location.shared,
        managed: location.managed,
        community,
    })
}

#[tauri::command]
pub async fn download_model(
    app: AppHandle,
    state: State<'_, AsrState>,
    model: String,
    directory: PathBuf,
) -> Result<(), String> {
    let job = begin_live_job(&state, "model-library")?;
    crate::updater::ensure_running(&app)?;
    if models_dir(&app)? != directory {
        return Err("Каталог изменился. Обновите список моделей".into());
    }
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    if model == "pyannote-community" {
        let mut emitter = ModelProgressEmitter::new(&app, "model-library", None, "downloading_speaker_model", "Скачивание модели диаризации");
        community_assets::ensure(
            &directory.join("pyannote-community"),
            &job.guard.cancelled,
            |progress| emitter.emit(progress),
        )
        .await?;
        emit_progress(&app, "model-library", "completed", Some(100.0), None, Some("Модель готова"));
        return Ok(());
    }
    job.prepare(&app, &model, Language::Auto).await?;
    emit_progress(&app, "model-library", "completed", Some(100.0), None, Some("Модель готова"));
    Ok(())
}

#[tauri::command]
pub async fn list_models(app: AppHandle) -> Result<Vec<ModelInfo>, String> {
    let dir = models_dir(&app)?;
    let mut result: Vec<_> = MODELS.iter().map(|(id, label, variant)| ModelInfo {
        id: *id,
        label: *label,
        installed_languages: Vec::new(),
        installed: model::is_usable_present(*variant, &dir.join(*id)),
    }).collect();
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    for (id, label, model) in [
        ("v4_ctc", "GigaAM v4 CTC", ZapformerModel::V4Ctc),
        ("v4_rnnt", "GigaAM v4 RNNT", ZapformerModel::V4Rnnt),
        ("multilingual_v2_rnnt", "GigaAM Multilingual v2 RNNT", ZapformerModel::MultilingualV2Rnnt),
    ] {
        if let Some(installed) = asr_zapformer_assets::installed_hint(&dir.join(id), model) {
            result.push(ModelInfo { id, label, installed, installed_languages: Vec::new() });
        }
    }
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    result.push(ModelInfo { id: TINYASR_ID, label: "TinyASR (75 языков, CPU INT4)",
        installed_languages: asr_tinyasr_assets::installed_languages(&tinyasr_dir(&app)?),
        installed: asr_tinyasr_assets::installed_hint(&tinyasr_dir(&app)?) });
    Ok(result)
}

// gigastt-core 2.22 owns the download, checksum and cleanup, but only reports
// progress to stderr. Count its staged files and newly published parts without
// touching other processes' downloads or guessing a Content-Length.
fn core_download_bytes(dir: &Path, missing: &[&str], suffix: &str) -> u64 {
    let Ok(entries) = std::fs::read_dir(dir) else { return 0 };
    entries.flatten().filter_map(|entry| {
        let name = entry.file_name();
        let name = name.to_str()?;
        let base = match name.rsplit_once(suffix) {
            Some((base, stamp)) if stamp.parse::<u128>().is_ok() => base,
            _ => name,
        };
        if !missing.contains(&base) { return None; }
        let meta = entry.metadata().ok()?;
        meta.is_file().then_some(meta.len())
    }).sum()
}

async fn prepare_core(app: &AppHandle, job_id: &str, variant: ModelVariant, directory: &str, cancelled: &AtomicBool) -> Result<(), String> {
    check_cancelled(cancelled)?;
    let dir = Path::new(directory);
    if model::is_usable_present(variant, dir) { return Ok(()); }
    let mut missing = variant.prequantized_files();
    missing.retain(|name| !dir.join(name).exists());
    let suffix = format!(".partial.{}.", std::process::id());
    let started = std::time::Instant::now();
    emit_progress(app, job_id, "downloading_model", None, None, Some("Скачивание модели"));
    let download = model::ensure_model_variant(Some(variant), directory);
    tokio::pin!(download);
    let mut cancel = tokio::time::interval(Duration::from_millis(250));
    let mut refresh = tokio::time::interval(Duration::from_secs(1));
    refresh.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    loop {
        tokio::select! {
            result = &mut download => {
                result.map_err(|err| format!("Не удалось подготовить модель: {err:#}"))?;
                return check_cancelled(cancelled);
            }
            _ = cancel.tick() => check_cancelled(cancelled)?,
            _ = refresh.tick() => {
                let bytes = core_download_bytes(dir, &missing, &suffix);
                let message = format!("Скачивание модели: {:.1} МиБ · {} с", bytes as f64 / 1_048_576.0, started.elapsed().as_secs());
                emit_progress_bytes(app, job_id, "downloading_model", None, None, Some(&message), Some((bytes, 0)));
            }
        }
    }
}

fn validate_job_id(id: &str) -> Result<(), String> {
    if id.is_empty() || id.len() > 128 || !id.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.')) {
        return Err("Недопустимый идентификатор задания".into());
    }
    Ok(())
}

fn find_model(id: &str) -> Result<(&'static str, SelectedModel), String> {
    if let Some((model_id, _, variant)) = MODELS.iter().find(|(model_id, _, _)| *model_id == id) {
        return Ok((*model_id, SelectedModel::Core(*variant)));
    }
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    match id {
        TINYASR_ID => return Ok((TINYASR_ID, SelectedModel::TinyAsr)),
        "v4_ctc" => return Ok(("v4_ctc", SelectedModel::Zapformer(ZapformerModel::V4Ctc))),
        "v4_rnnt" => return Ok(("v4_rnnt", SelectedModel::Zapformer(ZapformerModel::V4Rnnt))),
        "multilingual_v2_rnnt" => return Ok(("multilingual_v2_rnnt", SelectedModel::Zapformer(ZapformerModel::MultilingualV2Rnnt))),
        _ => {}
    }
    Err(format!("Неизвестная модель: {id}"))
}

pub(crate) fn validate_language(model: &str, value: Option<&str>) -> Result<Language, String> {
    let parsed = Language::parse(value)?;
    if model != TINYASR_ID && parsed != Language::Auto {
        return Err("Ручной выбор языка доступен только для TinyASR".into());
    }
    find_model(model)?;
    Ok(parsed)
}

fn validate_request(request: JobRequest) -> Result<ValidatedRequest, String> {
    validate_job_id(&request.job_id)?;
    let (model_id, variant) = find_model(&request.model)?;
    let _language = validate_language(&request.model, request.language.as_deref())?;
    let diarization_model = match request.diarization_model.as_deref() {
        Some("wespeaker_resnet34") => DiarizationModel::Wespeaker,
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        None | Some("pyannote-community") => DiarizationModel::Community,
        #[cfg(not(any(target_os = "linux", target_os = "windows")))]
        None => DiarizationModel::Wespeaker,
        Some(model) => return Err(format!("Неподдерживаемая модель диаризации: {model}")),
    };
    if request.podcast && request.inputs.len() < 2 {
        return Err("Для подкаста нужны хотя бы две дорожки".into());
    }
    if request.podcast && request.diarization {
        return Err("В режиме подкаста отключите диаризацию: спикеры определяются по дорожкам".into());
    }
    if request.inputs.is_empty() {
        return Err("Выберите хотя бы один файл".into());
    }
    let mut tracks = std::collections::HashSet::new();
    for input in &request.inputs {
        let path = Path::new(input);
        if !path.is_absolute() {
            return Err(format!("Путь к файлу должен быть абсолютным: {input}"));
        }
        let metadata = path.metadata().map_err(|err| format!("Не удалось открыть {input}: {err}"))?;
        if !metadata.is_file() || path.file_stem().is_none() {
            return Err(format!("Необычный или недопустимый файл: {input}"));
        }
        if request.podcast {
            #[cfg(unix)]
            let id = podcast::file_id(&metadata);
            #[cfg(windows)]
            let id = std::fs::File::open(path).and_then(|file| podcast::file_id(&file))
                .map_err(|err| format!("Не удалось проверить дорожку {input}: {err}"))?;
            if !tracks.insert(id) {
                return Err(format!("Дорожка подкаста выбрана повторно: {input}"));
            }
        }
    }
    let output_dir = PathBuf::from(&request.output_dir);
    if !output_dir.is_absolute() || !output_dir.is_dir() {
        return Err("Укажите существующую выходную папку с абсолютным путём".into());
    }
    // Check permission before downloading a model or spending time on inference.
    tempfile::NamedTempFile::new_in(&output_dir)
        .map_err(|err| format!("Не удалось записать в выходную папку: {err}"))?;
    if request.formats.is_empty() {
        return Err("Выберите хотя бы один формат результата".into());
    }
    let mut formats = Vec::with_capacity(request.formats.len());
    for name in &request.formats {
        let format = match name.as_str() {
            "txt" => ExportFormat::Txt,
            "json" => ExportFormat::Json,
            "srt" => ExportFormat::Srt,
            "vtt" => ExportFormat::Vtt,
            "md" => ExportFormat::Md,
            _ => return Err(format!("Неподдерживаемый формат: {name}")),
        };
        if formats.contains(&format) {
            return Err(format!("Формат выбран повторно: {name}"));
        }
        formats.push(format);
    }
    Ok(ValidatedRequest {
        job_id: request.job_id,
        inputs: request.inputs,
        variant,
        model_id,
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        language: _language,
        output_dir,
        formats,
        podcast: request.podcast,
        diarization: request.diarization,
        diarization_model,
    })
}

fn begin_job(state: &AsrState, id: &str) -> Result<JobGuard, String> {
    let mut active = state.active.lock().map_err(|_| "Не удалось открыть список заданий".to_string())?;
    if active.is_some() {
        return Err("Другое задание распознавания ещё выполняется".into());
    }
    let cancelled = Arc::new(AtomicBool::new(false));
    *active = Some(ActiveJob { id: id.to_owned(), cancelled: cancelled.clone() });
    Ok(JobGuard { active: state.active.clone(), cancelled })
}

pub(crate) fn begin_live_job(state: &AsrState, id: &str) -> Result<LiveAsrJob, String> {
    validate_job_id(id)?;
    Ok(LiveAsrJob {
        guard: begin_job(state, id)?,
        job_id: id.to_owned(),
        cache: state.engine.clone(),
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        zapformer_bundle: Mutex::new(None),
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        tinyasr_bundle: Mutex::new(None),
    })
}

pub(crate) fn check_cancelled(cancelled: &AtomicBool) -> Result<(), String> {
    if cancelled.load(Ordering::Relaxed) {
        Err("Задание отменено".into())
    } else {
        Ok(())
    }
}

#[tauri::command]
pub fn cancel_transcription(state: State<'_, AsrState>, job_id: String) -> Result<bool, String> {
    let active = state.active.lock().map_err(|_| "Не удалось открыть список заданий".to_string())?;
    if let Some(job) = active.as_ref().filter(|job| job.id == job_id) {
        job.cancelled.store(true, Ordering::Relaxed);
        Ok(true)
    } else {
        Ok(false)
    }
}

#[tauri::command]
pub async fn transcribe(app: AppHandle, state: State<'_, AsrState>, request: JobRequest) -> Result<JobResult, String> {
    let request = validate_request(request)?;
    let guard = begin_job(&state, &request.job_id)?;
    crate::updater::ensure_running(&app)?;
    let cancelled = guard.cancelled.clone();
    let engine_cache = state.engine.clone();
    let model_root = models_dir(&app)?;
    let community_dir = model_root.join("pyannote-community");
    let model_dir = model_root.join(request.model_id);
    let model_dir = model_dir.to_str().ok_or_else(|| "Путь к каталогу модели не поддерживается".to_string())?.to_owned();
    emit_progress(&app, &request.job_id, "preparing", None, None, Some("Подготовка распознавания"));
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    if request.diarization && request.diarization_model.is_community() {
        emit_progress(&app, &request.job_id, "preparing", None, None, Some("Проверка локальных файлов Community-1"));
        let mut emitter = ModelProgressEmitter::new(&app, &request.job_id, None, "downloading_speaker_model", "Скачивание модели диаризации");
        community_assets::ensure(&community_dir, &cancelled, |progress| emitter.emit(progress)).await?;
        check_cancelled(&cancelled)?;
    }

    let bundle: Option<PathBuf> = match request.variant {
        SelectedModel::Core(variant) => {
            prepare_core(&app, &request.job_id, variant, &model_dir, &cancelled).await?;
            None
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        SelectedModel::TinyAsr => {
            let mut emitter = ModelProgressEmitter::new(&app, &request.job_id, None, "downloading_model", "Скачивание модели");
            Some(asr_tinyasr_assets::ensure(&tinyasr_dir(&app)?, request.language, &cancelled, |progress| emitter.emit(progress)).await?)
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        SelectedModel::Zapformer(model) => {
            emit_progress(&app, &request.job_id, "preparing", None, None, Some("Проверка файлов модели на диске"));
            let mut emitter = ModelProgressEmitter::new(&app, &request.job_id, None, "downloading_model", "Скачивание модели");
            Some(asr_zapformer_assets::ensure(Path::new(&model_dir), model, &cancelled, |progress| emitter.emit(progress)).await?)
        }
    };
    if request.diarization && !request.diarization_model.is_community() {
        check_cancelled(&cancelled)?;
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        let download = {
            let mut emitter = ModelProgressEmitter::new(&app, &request.job_id, None, "downloading_speaker_model", "Скачивание модели диаризации");
            long_diarization::ensure_speaker_model(Path::new(&model_dir), &cancelled, move |progress| emitter.emit(progress))
        };
        #[cfg(not(any(target_os = "linux", target_os = "windows")))]
        let download = {
            if !Path::new(&model_dir).join(model::SPEAKER_MODEL_FILE).is_file() {
                emit_progress(&app, &request.job_id, "downloading_speaker_model", None, None, Some("Загрузка модели распознавания говорящих"));
            }
            model::ensure_speaker_model(&model_dir)
        };
        tokio::pin!(download);
        loop {
            tokio::select! {
                result = &mut download => {
                    result.map_err(|err| format!("Не удалось подготовить модель говорящих: {err:#}"))?;
                    break;
                }
                _ = tokio::time::sleep(Duration::from_millis(250)) => check_cancelled(&cancelled)?,
            }
        }
    }
    check_cancelled(&cancelled)?;
    let saved_paths = Arc::new(Mutex::new(Vec::<String>::new()));
    let saved_in_worker = saved_paths.clone();
    let job = tauri::async_runtime::spawn_blocking(move || {
        // Keep the job registered until the blocking worker actually exits.
        let _guard = guard;
        run_job(&app, request, &model_dir, &community_dir, bundle.as_deref(), &engine_cache, &cancelled, &saved_in_worker)
    });
    let result = match job.await {
        Ok(result) => result,
        Err(err) => Err(format!("Ошибка фонового задания: {err}")),
    };
    result.map_err(|error| {
        let paths = saved_paths.lock().unwrap_or_else(|err| err.into_inner());
        if paths.is_empty() { error } else {
            format!("{error}\nУже сохранённые файлы (не удалены):\n{}", paths.join("\n"))
        }
    })
}

fn get_engine(app: &AppHandle, job_id: &str, variant: ModelVariant, needs_speaker: bool, model_dir: &str, cache: &Mutex<Option<CachedEngine>>, cancelled: &AtomicBool) -> Result<Arc<Engine>, String> {
    check_cancelled(cancelled)?;
    let previous = cache.lock().map_err(|_| "Не удалось открыть кэш модели".to_string())?.take();
    if let Some(entry) = previous {
        if entry.directory == model_dir
            && entry.variant == variant
            && (!needs_speaker || entry.engine.has_speaker_encoder())
        {
            let engine = entry.engine.clone();
            *cache.lock().map_err(|_| "Не удалось сохранить кэш модели".to_string())? = Some(entry);
            return Ok(engine);
        }
        drop(entry);
    }
    check_cancelled(cancelled)?;
    emit_progress(app, job_id, "loading_model", None, None, Some("Загрузка модели в память"));
    let threads = thread::available_parallelism().map(|n| n.get().min(4)).unwrap_or(1);
    let engine = Arc::new(Engine::load_with_execution_provider(model_dir, Some(variant), 1, 1, 0, threads, None, gigastt_core::ExecutionProviderChoice::Cpu)
        .map_err(|err| format!("Не удалось загрузить модель: {err}"))?);
    if needs_speaker && !engine.has_speaker_encoder() {
        return Err("Модель говорящих не найдена после подготовки".into());
    }
    *cache.lock().map_err(|_| "Не удалось сохранить кэш модели".to_string())? = Some(CachedEngine {
        directory: model_dir.to_owned(),
        variant,
        engine: engine.clone(),
    });
    Ok(engine)
}

fn run_job(app: &AppHandle, request: ValidatedRequest, model_dir: &str, community_dir: &Path, bundle: Option<&Path>, cache: &Mutex<Option<CachedEngine>>, cancelled: &Arc<AtomicBool>, saved_paths: &Mutex<Vec<String>>) -> Result<JobResult, String> {
    let engine = match request.variant {
        SelectedModel::Core(variant) => Some(get_engine(app, &request.job_id, variant, request.diarization && !request.diarization_model.is_community(), model_dir, cache, cancelled)?),
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        SelectedModel::Zapformer(_) | SelectedModel::TinyAsr => {
            drop(cache.lock().map_err(|_| "Не удалось открыть кэш модели".to_string())?.take());
            None
        }
    };
    #[cfg(any(target_os = "linux", target_os = "windows"))]
    let tinyasr = if matches!(request.variant, SelectedModel::TinyAsr) {
        emit_progress(app, &request.job_id, "loading_model", None, None, Some("Загрузка TinyASR / TinyLID"));
        Some(TinyAsr::load(bundle.ok_or("Не подготовлена модель TinyASR")?, request.language, cancelled)?)
    } else { None };
    check_cancelled(cancelled)?;
    let mut podcast = request.podcast.then(podcast::Podcast::default);
    let mut files = Vec::with_capacity(request.inputs.len());
    let mut pending = Vec::with_capacity(request.inputs.len());
    for (index, input) in request.inputs.iter().enumerate() {
        check_cancelled(cancelled)?;
        let duration = audio::probe_duration_file(input).ok().flatten().filter(|d| d.is_finite() && *d > 0.0);
        let mut processed = None;
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        let mut language_segments = None;
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        let community = (request.diarization && request.diarization_model.is_community()).then_some(community_dir);
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if let Some(model) = tinyasr.as_ref() {
            let (file, languages) = long_diarization::transcribe_tinyasr(
                app, &request.job_id, input, model_dir, model, request.language, request.diarization, community, cancelled,
            )?;
            processed = Some(file);
            language_segments = Some(languages);
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if let SelectedModel::Zapformer(model) = request.variant {
            let directory = bundle.ok_or_else(|| "Не подготовлен каталог модели".to_string())?;
            processed = Some(long_diarization::transcribe_zapformer(
                app, &request.job_id, input, model_dir, directory, model, request.diarization, community, cancelled,
            )?);
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if processed.is_none() {
            if let Some(directory) = community {
                let engine = engine.as_ref().ok_or("Модель не загружена")?;
                processed = Some(ProcessedFile::Long(long_diarization::transcribe_community(
                    app, &request.job_id, input, model_dir, directory, engine, cancelled,
                )?));
            }
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        if processed.is_none() && request.diarization && duration.is_some_and(|seconds| seconds > 1_800.0) {
            let engine = engine.as_ref().ok_or("Модель не загружена")?;
            processed = long_diarization::try_transcribe(app, &request.job_id, input, model_dir, engine, cancelled)?
                .map(ProcessedFile::Long);
        }
        if processed.is_none() {
            let engine = engine.as_ref().ok_or("Модель не загружена")?;
            let counter = Arc::new(AtomicU64::new(0));
            let message = if request.diarization { "Распознавание и диаризация файла" } else { "Распознавание файла" };
            let initial_percent = if cfg!(any(target_os = "linux", target_os = "windows")) && request.diarization && duration.is_none() {
                None
            } else {
                Some(index as f64 / request.inputs.len() as f64 * 100.0)
            };
            emit_progress(app, &request.job_id, "transcribing", initial_percent, Some(input), Some(message));
            let watcher = ProgressWatcher::start(app.clone(), request.job_id.clone(), input.clone(), index, request.inputs.len(), duration, counter.clone());
            let mut session = engine.pool.checkout_blocking().map_err(|err| format!("Не удалось занять сессию модели: {err}"))?;
            let outcome = request.diarization.then(|| Arc::new(OnceLock::new()));
            let transcription = engine.transcribe_request(
                TranscribeRequest::new(TranscribeSource::Path(input))
                    .with_abort(Some(cancelled.clone()))
                    .with_progress(Some(counter))
                    .with_diarization(request.diarization)
                    .with_diarization_outcome(outcome.clone()),
                &mut session,
            );
            drop(session);
            drop(watcher);
            if request.podcast { check_cancelled(cancelled)?; }
            let transcription = match transcription {
                Ok(transcription) => Some(transcription),
                Err(error) => {
                    #[cfg(any(target_os = "linux", target_os = "windows"))]
                    {
                        let may_be_long = request.diarization
                            && matches!(&error, GigasttError::AudioTooLong { .. } | GigasttError::InvalidAudio { .. });
                        let original = match &error {
                            GigasttError::AudioTooLong { limit_secs, .. } if request.diarization =>
                                format!("Стандартная диаризация файла {input} ограничена {limit_secs:.0} с"),
                            _ => format!("Не удалось распознать {input}: {error}"),
                        };
                        if may_be_long {
                            match long_diarization::try_transcribe(app, &request.job_id, input, model_dir, &engine, cancelled) {
                                Ok(Some(long)) => { processed = Some(ProcessedFile::Long(long)); None }
                                Ok(None) => return Err(original),
                                Err(error) => return Err(format!("{original}\nПодготовка длинной записи: {error}")),
                            }
                        } else {
                            return Err(original);
                        }
                    }
                    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
                    return Err(format_transcription_error(input, request.diarization, error));
                }
            };
            check_cancelled(cancelled)?;
            if let Some(transcription) = transcription {
                let diarization_outcome = outcome.as_ref().and_then(|sink| sink.get()).copied();
                #[cfg(any(target_os = "linux", target_os = "windows"))]
                if request.diarization && matches!(diarization_outcome, Some(DiarizationOutcome::DurationCeiling { .. })) {
                    processed = long_diarization::try_transcribe(app, &request.job_id, input, model_dir, &engine, cancelled)?
                        .map(ProcessedFile::Long);
                }
                if processed.is_none() {
                    let segments = if request.diarization {
                        if matches!(diarization_outcome, Some(DiarizationOutcome::NoSpeakerModel)) {
                            let mut cached = cache.lock().map_err(|_| "Не удалось открыть кэш модели".to_string())?;
                            if cached.as_ref().is_some_and(|entry| Arc::ptr_eq(&entry.engine, &engine)) {
                                *cached = None;
                            }
                        }
                        validate_diarization_outcome(diarization_outcome, &transcription.words)
                            .map_err(|err| format!("Не удалось выполнить диаризацию {input}: {err}"))?;
                        Some(export::to_transcript_segments(&transcription.words))
                    } else {
                        None
                    };
                    let diarized_text = segments.as_ref().map(|segments| render_speaker_text(segments));
                    processed = Some(ProcessedFile::Regular { transcription, segments, diarized_text });
                }
            }
        }
        let processed = processed.ok_or_else(|| "Не получен результат распознавания".to_string())?;
        if let Some(session) = podcast.as_mut() {
            check_cancelled(cancelled)?;
            match processed {
                ProcessedFile::Regular { transcription, .. } => session.push(transcription, duration)
                    .map_err(|error| format!("{input}: {error}"))?,
                #[cfg(any(target_os = "linux", target_os = "windows"))]
                ProcessedFile::Long(_) => return Err("Диаризация недоступна в режиме подкаста".into()),
            }
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            if let Some(languages) = language_segments {
                session.languages.extend(languages);
            }
            // No per-track export or playback registration for a shared timeline.
            continue;
        }
        let file_id = format!("{}-{index}", request.job_id);
        let duration_ms = timing_duration_ms(&processed, duration);
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        let languages: Vec<crate::transcript::LanguageRange> = language_segments
            .as_ref()
            .map(|segments| segments.iter().map(|segment| crate::transcript::LanguageRange {
                start_ms: crate::transcript::seconds_to_ms(segment.start),
                end_ms: crate::transcript::seconds_to_ms(segment.end),
                code: segment.language.to_owned(),
            }).collect())
            .unwrap_or_default();
        #[cfg(not(any(target_os = "linux", target_os = "windows")))]
        let languages: Vec<crate::transcript::LanguageRange> = Vec::new();
        pending.push(crate::transcript::ResultSource {
            file_id: file_id.clone(),
            path: PathBuf::from(input),
            duration_ms,
            segments: timing_segments(&processed, duration_ms),
            languages,
        });
        let saving_percent = match &processed {
            ProcessedFile::Regular { .. } => Some((index + 1) as f64 / request.inputs.len() as f64 * 100.0),
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            ProcessedFile::Long(_) => None,
        };
        emit_progress(app, &request.job_id, "saving", saving_percent, Some(input), Some("Сохранение результата"));
        let mut outputs = Vec::with_capacity(request.formats.len());
        for format in &request.formats {
            check_cancelled(cancelled)?;
            let content = match &processed {
                ProcessedFile::Regular { transcription, diarized_text, .. } => match (format, diarized_text) {
                    (ExportFormat::Txt, Some(text)) => text.clone(),
                    (ExportFormat::Md, Some(text)) => format!("# Transcript\n\n{text}\n"),
                    (ExportFormat::Md, None) => format!("# Transcript\n\n{}\n", transcription.text),
                    #[cfg(any(target_os = "linux", target_os = "windows"))]
                    (ExportFormat::Json, _) if language_segments.is_some() =>
                        serde_json::json!({ "text": transcription.text, "words": transcription.words, "duration": transcription.duration_s }).to_string(),
                    _ => format.render(transcription, &RenderOpts::default()),
                },
                #[cfg(any(target_os = "linux", target_os = "windows"))]
                ProcessedFile::Long(result) => long_diarization::render(*format, result)?,
            };
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            let content = if *format == ExportFormat::Json {
                if let Some(languages) = &language_segments {
                    let mut json: serde_json::Value = serde_json::from_str(&content).map_err(|e| e.to_string())?;
                    json["language_segments"] = serde_json::to_value(languages).map_err(|e| e.to_string())?;
                    json.to_string()
                } else { content }
            } else { content };
            let path = save_output(&request.output_dir, Path::new(input), *format, content.as_bytes())
                .map_err(|err| format!("Не удалось сохранить результат для {input}: {err}"))?;
            let path = path.to_string_lossy().into_owned();
            saved_paths.lock().map_err(|_| "Не удалось записать список сохранённых файлов".to_string())?.push(path.clone());
            outputs.push(OutputFile { format: format.to_string(), path });
        }
        let (transcript, segments) = match processed {
            ProcessedFile::Regular { transcription, segments, diarized_text } =>
                (diarized_text.unwrap_or(transcription.text), segments.map(ResultSegments::Regular)),
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            ProcessedFile::Long(result) => (result.transcript, Some(ResultSegments::Long(result.segments))),
        };
        files.push(FileResult { input_path: input.clone(), tracks: None, file_id: Some(file_id), transcript, outputs, segments,
            #[cfg(any(target_os = "linux", target_os = "windows"))]
            language_segments,
        });
    }
    if let Some(session) = podcast {
        check_cancelled(cancelled)?;
        emit_progress(app, &request.job_id, "saving", None, None, Some("Сохранение подкаста"));
        files.push(session.finish(&request, cancelled)?);
    } else {
        crate::transcript::register_batch(pending);
    }
    emit_progress(app, &request.job_id, "completed", Some(100.0), None, Some("Распознавание завершено"));
    Ok(JobResult { files })
}

fn timing_duration_ms(processed: &ProcessedFile, fallback_seconds: Option<f64>) -> u64 {
    let seconds = match processed {
        ProcessedFile::Regular { transcription, .. } => transcription.duration_s,
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        ProcessedFile::Long(result) => result.transcription.duration_s,
    };
    let seconds = if seconds.is_finite() && seconds > 0.0 {
        seconds
    } else {
        fallback_seconds.filter(|value| value.is_finite() && *value > 0.0).unwrap_or(0.0)
    };
    crate::transcript::seconds_to_ms(seconds)
}

fn timing_segments(processed: &ProcessedFile, duration_ms: u64) -> Vec<crate::transcript::SegmentSource> {
    use crate::transcript::{seconds_to_ms, SegmentSource};
    let mut sources = Vec::new();
    match processed {
        ProcessedFile::Regular { transcription, segments, .. } => {
            if let Some(segments) = segments {
                for segment in segments {
                    let speaker = match segment.speaker {
                        Some(number) => format!("SPEAKER_{number}"),
                        None => "SPEAKER_UNKNOWN".to_owned(),
                    };
                    sources.push(SegmentSource {
                        text: segment.text.clone(),
                        start_ms: seconds_to_ms(segment.start),
                        end_ms: seconds_to_ms(segment.end),
                        speaker: Some(speaker),
                        words: segment.words.clone(),
                    });
                }
            } else {
                for segment in export::to_transcript_segments(&transcription.words) {
                    sources.push(SegmentSource {
                        text: segment.text,
                        start_ms: seconds_to_ms(segment.start),
                        end_ms: seconds_to_ms(segment.end),
                        speaker: None,
                        words: segment.words,
                    });
                }
            }
            if sources.is_empty() && !transcription.text.is_empty() {
                sources.push(SegmentSource {
                    text: transcription.text.clone(),
                    start_ms: 0,
                    end_ms: duration_ms,
                    speaker: None,
                    words: Vec::new(),
                });
            }
        }
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        ProcessedFile::Long(result) => {
            for tagged in &result.segments {
                let speaker = match tagged.speaker_status {
                    long_diarization::SpeakerStatus::Known(number) => format!("SPEAKER_{number}"),
                    long_diarization::SpeakerStatus::Unknown => "SPEAKER_UNKNOWN".to_owned(),
                    long_diarization::SpeakerStatus::Overlap => "SPEAKER_OVERLAP".to_owned(),
                };
                sources.push(SegmentSource {
                    text: tagged.segment.text.clone(),
                    start_ms: seconds_to_ms(tagged.segment.start),
                    end_ms: seconds_to_ms(tagged.segment.end),
                    speaker: Some(speaker),
                    words: tagged.segment.words.clone(),
                });
            }
            if sources.is_empty() && !result.transcription.text.is_empty() {
                sources.push(SegmentSource {
                    text: result.transcription.text.clone(),
                    start_ms: 0,
                    end_ms: duration_ms,
                    speaker: None,
                    words: Vec::new(),
                });
            }
        }
    }
    sources
}

pub(crate) fn register_live_recording(
    file_id: String,
    path: String,
    duration_ms: u64,
    text: String,
    words: Vec<WordInfo>,
) -> Result<(), String> {
    crate::transcript::register_live(file_id, PathBuf::from(path), duration_ms, text, words)
}

pub(crate) fn unregister_recording(file_id: &str) -> bool {
    crate::transcript::remove(file_id)
}

fn format_transcription_error(input: &str, diarization: bool, error: GigasttError) -> String {
    match error {
        GigasttError::AudioTooLong { limit_secs, .. } if diarization =>
            format!("Диаризация файла {input} поддерживает записи не длиннее {limit_secs:.0} с. Предел превышен; результат для этого файла не сохранён."),
        err => format!("Не удалось распознать {input}: {err}"),
    }
}

fn validate_diarization_outcome(outcome: Option<DiarizationOutcome>, words: &[WordInfo]) -> Result<(), String> {
    match outcome {
        Some(DiarizationOutcome::Applied) if words.is_empty() || words.iter().any(|word| word.speaker.is_some()) => Ok(()),
        Some(DiarizationOutcome::Applied) => Err("Речь распознана, но модель не определила ни одного говорящего".into()),
        Some(DiarizationOutcome::NoSpeakerModel) => Err("Модель говорящих отсутствует или не загрузилась; проверьте файл модели".into()),
        Some(DiarizationOutcome::DurationCeiling { input_secs, ceiling_secs }) =>
            Err(format!("Длительность {input_secs:.0} с превышает предел диаризации {ceiling_secs:.0} с")),
        Some(DiarizationOutcome::Failed) => Err("Ошибка модели или алгоритма диаризации".into()),
        _ => Err("Не получен результат диаризации".into()),
    }
}

fn render_speaker_text(segments: &[Segment]) -> String {
    let mut text = String::new();
    for segment in segments {
        if !text.is_empty() {
            text.push_str("\n\n");
        }
        match segment.speaker {
            Some(speaker) => text.push_str(&format!("[SPEAKER_{speaker}] ")),
            None => text.push_str("[SPEAKER_UNKNOWN] "),
        }
        text.push_str(&segment.text);
    }
    text
}

// Poll only real engine sample counts. Missing container duration is reported
// as indeterminate rather than an invented percentage.
struct ProgressWatcher {
    done: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

impl ProgressWatcher {
    fn start(app: AppHandle, job_id: String, input: String, index: usize, total: usize, duration: Option<f64>, counter: Arc<AtomicU64>) -> Self {
        let done = Arc::new(AtomicBool::new(false));
        let stopped = done.clone();
        let thread = thread::spawn(move || {
            let mut last = 0;
            while !stopped.load(Ordering::Relaxed) {
                thread::park_timeout(Duration::from_millis(300));
                if stopped.load(Ordering::Relaxed) { break; }
                let samples = counter.load(Ordering::Acquire);
                if samples == last { continue; }
                last = samples;
                let percent = duration.map(|seconds| {
                    let fraction = (samples as f64 / (seconds * 16_000.0)).clamp(0.0, 1.0);
                    (index as f64 + fraction) / total as f64 * 100.0
                });
                emit_progress(&app, &job_id, "transcribing", percent, Some(&input), Some("Распознавание файла"));
            }
        });
        Self { done, thread: Some(thread) }
    }
}

impl Drop for ProgressWatcher {
    fn drop(&mut self) {
        self.done.store(true, Ordering::Relaxed);
        if let Some(thread) = self.thread.take() {
            thread.thread().unpark();
            let _ = thread.join();
        }
    }
}

fn push_subtitle_time(output: &mut String, seconds: f64, separator: char) {
    use std::fmt::Write as _;
    let millis = if seconds.is_finite() && seconds > 0.0 { (seconds * 1000.0).round() as u64 } else { 0 };
    write!(output, "{:02}:{:02}:{:02}{}{:03}", millis / 3_600_000, millis / 60_000 % 60, millis / 1000 % 60, separator, millis % 1000)
        .expect("writing to a string cannot fail");
}

fn stage_output(directory: &Path, bytes: &[u8]) -> io::Result<tempfile::NamedTempFile> {
    let mut staged = tempfile::NamedTempFile::new_in(directory)?;
    staged.write_all(bytes)?;
    staged.as_file().sync_all()?;
    Ok(staged)
}

fn output_path(directory: &Path, stem: &std::ffi::OsStr, format: ExportFormat, suffix: u32) -> PathBuf {
    let mut name = OsString::from(stem);
    name.push(".gigaam");
    if suffix != 0 { name.push(format!(" ({suffix})")); }
    name.push(".");
    name.push(format.extension());
    directory.join(name)
}

fn save_output(directory: &Path, input: &Path, format: ExportFormat, bytes: &[u8]) -> io::Result<PathBuf> {
    let stem = input.file_stem().ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "input filename has no stem"))?;
    let mut staged = stage_output(directory, bytes)?;
    for suffix in 0..=u32::MAX {
        let destination = output_path(directory, stem, format, suffix);
        match staged.persist_noclobber(&destination) {
            Ok(_) => return Ok(destination),
            Err(err) if err.error.kind() == io::ErrorKind::AlreadyExists => staged = err.file,
            Err(err) => return Err(err.error),
        }
    }
    Err(io::Error::new(io::ErrorKind::AlreadyExists, "no available output filename"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn core_download_counts_only_missing_parts_owned_by_this_process() {
        let dir = tempfile::tempdir().unwrap();
        for name in ["encoder.partial.12.37", "encoder.partial.123.37", "vocab", "cached", "other.partial.12.37"] {
            std::fs::write(dir.path().join(name), b"abc").unwrap();
        }
        let count = || core_download_bytes(dir.path(), &["encoder", "vocab"], ".partial.12.");
        assert_eq!(count(), 6);
        std::fs::rename(dir.path().join("encoder.partial.12.37"), dir.path().join("encoder")).unwrap();
        assert_eq!(count(), 6);
    }

    #[test]
    fn saves_without_overwriting_existing_outputs() {
        let dir = tempfile::tempdir().unwrap();
        let input = dir.path().join("audio.wav");
        let existing = dir.path().join("audio.gigaam.txt");
        std::fs::write(&existing, b"keep me").unwrap();
        let output = save_output(dir.path(), &input, ExportFormat::Txt, b"new transcript").unwrap();
        assert_eq!(std::fs::read(existing).unwrap(), b"keep me");
        assert_eq!(output.file_name().unwrap(), "audio.gigaam (1).txt");
        assert_eq!(std::fs::read(output).unwrap(), b"new transcript");
    }

    #[test]
    fn validates_models_formats_and_paths() {
        let dir = tempfile::tempdir().unwrap();
        let input = dir.path().join("audio.wav");
        std::fs::write(&input, b"audio").unwrap();
        let request = |model: &str, formats: Vec<&str>| JobRequest {
            job_id: "job-1".into(),
            inputs: vec![input.to_string_lossy().into_owned()],
            model: model.into(),
            language: None,
            output_dir: dir.path().to_string_lossy().into_owned(),
            formats: formats.into_iter().map(str::to_owned).collect(),
            podcast: false,
            diarization: false,
            diarization_model: None,
        };
        for (id, _, _) in MODELS {
            assert!(validate_request(request(id, vec!["txt", "srt"])).is_ok());
        }
        assert!(validate_request(request("unknown", vec!["txt"])).is_err());
        assert!(validate_request(request("v3_e2e_rnnt", vec!["txt", "txt"])).is_err());
        assert!(validate_request(request("v3_e2e_rnnt", vec!["exe"])).is_err());
    }

    #[test]
    fn tinyasr_ipc_language_tracks_only_supported_model() {
        assert!(validate_language("v3_e2e_rnnt", Some("uk")).is_err());
        assert_eq!(validate_language("v3_e2e_rnnt", None).unwrap(), Language::Auto);
        if cfg!(any(target_os = "linux", target_os = "windows")) {
            assert_eq!(validate_language(TINYASR_ID, None).unwrap(), Language::Auto);
            assert_eq!(validate_language(TINYASR_ID, Some("ru")).unwrap(), Language::Ru);
            assert_eq!(validate_language(TINYASR_ID, Some("en")).unwrap(), Language::En);
            assert_eq!(validate_language(TINYASR_ID, Some("uk")).unwrap(), Language::Uk);
            assert!(validate_language(TINYASR_ID, Some("xx")).is_err());
        }
    }

    #[test]
    fn podcast_requires_multiple_tracks_and_no_diarization() {
        let dir = tempfile::tempdir().unwrap();
        let a = dir.path().join("a.wav");
        let b = dir.path().join("b.wav");
        std::fs::write(&a, b"a").unwrap();
        std::fs::write(&b, b"b").unwrap();
        let request = |inputs: &[&Path], diarization: bool| {
            validate_request(serde_json::from_value(serde_json::json!({
                "job_id": "job-1", "model": "v3_e2e_rnnt", "inputs": inputs,
                "output_dir": dir.path(), "formats": ["txt"], "podcast": true,
                "diarization": diarization,
            })).unwrap())
        };
        assert!(request(&[&a], false).is_err());
        assert!(request(&[&a, &b], true).is_err());
        assert!(!request(&[&a, &b], false).unwrap().diarization);
    }

    #[test]
    fn podcast_rejects_repeated_tracks_but_not_identical_copies_or_batch_inputs() {
        let dir = tempfile::tempdir().unwrap();
        let track = dir.path().join("track.wav");
        let copy = dir.path().join("copy.wav");
        let link = dir.path().join("link.wav");
        std::fs::write(&track, b"audio").unwrap();
        std::fs::copy(&track, &copy).unwrap();
        std::fs::hard_link(&track, &link).unwrap();
        let request = |last: &Path, podcast: bool| {
            validate_request(serde_json::from_value(serde_json::json!({
                "job_id": "job-1", "model": "v3_e2e_rnnt", "inputs": [track, last],
                "output_dir": dir.path(), "formats": ["txt"], "podcast": podcast,
            })).unwrap())
        };
        assert!(request(&copy, true).is_ok());
        assert!(request(&track, false).is_ok());
        assert!(request(&track, true).is_err());
        assert!(request(&link, true).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn podcast_rejects_a_symlink_to_an_earlier_track() {
        let dir = tempfile::tempdir().unwrap();
        let track = dir.path().join("track.wav");
        let other = dir.path().join("other.wav");
        let link = dir.path().join("link.wav");
        std::fs::write(&track, b"audio").unwrap();
        std::fs::write(&other, b"other").unwrap();
        std::os::unix::fs::symlink(&track, &link).unwrap();
        let request = serde_json::from_value(serde_json::json!({
            "job_id": "job-1", "model": "v3_e2e_rnnt", "inputs": [track, other, link],
            "output_dir": dir.path(), "formats": ["txt"], "podcast": true,
        })).unwrap();
        assert!(validate_request(request).is_err());
    }

    #[test]
    fn diarization_ipc_is_optional_and_validated() {
        let dir = tempfile::tempdir().unwrap();
        let input = dir.path().join("audio.wav");
        std::fs::write(&input, b"audio").unwrap();
        let mut request = serde_json::json!({
            "job_id": "job-1",
            "inputs": [input],
            "model": "v3_e2e_rnnt",
            "output_dir": dir.path(),
            "formats": ["txt"]
        });
        let plain: JobRequest = serde_json::from_value(request.clone()).unwrap();
        assert!(!validate_request(plain).unwrap().diarization);
        request["diarization"] = serde_json::json!(true);
        let default: JobRequest = serde_json::from_value(request.clone()).unwrap();
        let legacy = {
            request["diarization_model"] = serde_json::json!("wespeaker_resnet34");
            serde_json::from_value(request.clone()).unwrap()
        };
        let legacy = validate_request(legacy).unwrap();
        assert_eq!(legacy.diarization_model, DiarizationModel::Wespeaker);
        assert!(!legacy.diarization_model.is_community());
        assert_eq!(available_diarization_models()[0], default_diarization_model());
        #[cfg(any(target_os = "linux", target_os = "windows"))]
        {
            assert_eq!(default_diarization_model(), "pyannote-community");
            assert_eq!(validate_request(default).unwrap().diarization_model, DiarizationModel::Community);
            assert_eq!(available_diarization_models(), &["pyannote-community", "wespeaker_resnet34"]);
            request["diarization_model"] = serde_json::json!("pyannote-community");
            let community: JobRequest = serde_json::from_value(request.clone()).unwrap();
            assert_eq!(validate_request(community).unwrap().diarization_model, DiarizationModel::Community);
        }
        #[cfg(not(any(target_os = "linux", target_os = "windows")))]
        {
            assert_eq!(default_diarization_model(), "wespeaker_resnet34");
            assert_eq!(validate_request(default).unwrap().diarization_model, DiarizationModel::Wespeaker);
            assert_eq!(available_diarization_models(), &["wespeaker_resnet34"]);
            request["diarization_model"] = serde_json::json!("pyannote-community");
            let unsupported: JobRequest = serde_json::from_value(request.clone()).unwrap();
            assert!(validate_request(unsupported).is_err());
        }
        for model in ["pyannote", "community-1", "pyannote/speaker-diarization-community-1"] {
            request["diarization_model"] = serde_json::json!(model);
            let unsupported: JobRequest = serde_json::from_value(request.clone()).unwrap();
            let error = validate_request(unsupported).err().unwrap();
            assert!(error.contains(model), "unexpected error for {model}: {error}");
        }
    }

    #[test]
    fn diarization_failures_are_not_silently_saved() {
        let labeled = vec![WordInfo::new("hello", 0.0, 0.4, 0.9, Some(0))];
        let unknown = vec![WordInfo::new("hello", 0.0, 0.4, 0.9, None)];
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::Applied), &labeled).is_ok());
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::Applied), &[]).is_ok());
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::Applied), &unknown).is_err());
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::NoSpeakerModel), &labeled).is_err());
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::Failed), &labeled).is_err());
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::DurationCeiling { input_secs: 4000.0, ceiling_secs: 3600.0 }), &labeled).is_err());
        assert!(validate_diarization_outcome(None, &labeled).is_err());
    }

    #[test]
    fn diarization_duration_error_does_not_claim_observed_length_is_total() {
        let error = GigasttError::AudioTooLong { observed_secs: 1800.01, limit_secs: 1800.0 };
        assert_eq!(
            format_transcription_error("meeting.wav", true, error),
            "Диаризация файла meeting.wav поддерживает записи не длиннее 1800 с. Предел превышен; результат для этого файла не сохранён."
        );
    }

    #[test]
    fn diarized_exports_keep_speakers_and_do_not_guess_uncovered_words() {
        let words = vec![
            WordInfo::new("hello", 0.0, 0.4, 0.9, Some(0)),
            WordInfo::new("unknown", 0.5, 0.8, 0.9, None),
            WordInfo::new("goodbye", 1.0, 1.4, 0.9, Some(1)),
        ];
        let segments = export::to_transcript_segments(&words);
        let text = render_speaker_text(&segments);
        assert_eq!(text, "[SPEAKER_0] hello\n\n[SPEAKER_UNKNOWN] unknown\n\n[SPEAKER_1] goodbye");
        let result = gigastt_core::inference::TranscribeResult {
            text: "hello unknown goodbye".into(),
            words,
            duration_s: 1.4,
            confidence: Some(0.9),
        };
        let json: serde_json::Value = serde_json::from_str(&ExportFormat::Json.render(&result, &RenderOpts::default())).unwrap();
        assert_eq!(json["words"][0]["speaker"], 0);
        assert!(json["words"][1].get("speaker").is_none());
        assert_eq!(json["words"][2]["speaker"], 1);
        for format in [ExportFormat::Srt, ExportFormat::Vtt] {
            let output = format.render(&result, &RenderOpts::default());
            assert!(output.contains("[SPEAKER_0] hello"));
            assert!(output.contains("[SPEAKER_1] goodbye"));
        }
    }

    #[test]
    fn already_attributed_words_keep_long_timestamps_and_unknown_speakers_in_exports() {
        // This exercises exports only: it does not establish speaker identity.
        let words = vec![
            WordInfo::new("before", 1799.5, 1799.75, 0.9, Some(0)),
            WordInfo::new("unknown", 1800.0, 1800.25, 0.9, None),
            WordInfo::new("other", 1800.5, 1801.0, 0.9, Some(1)),
            WordInfo::new("returns", 3600.5, 3601.0, 0.9, Some(0)),
        ];
        assert!(validate_diarization_outcome(Some(DiarizationOutcome::Applied), &words).is_ok());
        let segments = export::to_transcript_segments(&words);
        assert_eq!(
            render_speaker_text(&segments),
            "[SPEAKER_0] before\n\n[SPEAKER_UNKNOWN] unknown\n\n[SPEAKER_1] other\n\n[SPEAKER_0] returns"
        );
        let result = gigastt_core::inference::TranscribeResult {
            text: "before unknown other returns".into(),
            words,
            duration_s: 3601.0,
            confidence: Some(0.9),
        };
        let json: serde_json::Value = serde_json::from_str(
            &ExportFormat::Json.render(&result, &RenderOpts::default()),
        ).unwrap();
        assert_eq!(json["words"][0]["speaker"], 0);
        assert!(json["words"][1].get("speaker").is_none());
        assert_eq!(json["words"][2]["speaker"], 1);
        assert_eq!(json["words"][3]["speaker"], 0);
        assert_eq!(json["words"][0]["start"], 1799.5);
        assert_eq!(json["words"][1]["start"], 1800.0);
        assert_eq!(json["words"][1]["end"], 1800.25);
        assert_eq!(json["words"][3]["start"], 3600.5);
        assert_eq!(json["words"][3]["end"], 3601.0);
        let srt = ExportFormat::Srt.render(&result, &RenderOpts::default());
        assert!(srt.contains("00:29:59,500"));
        assert!(srt.contains("01:00:00,500"));
        let vtt = ExportFormat::Vtt.render(&result, &RenderOpts::default());
        assert!(vtt.contains("00:29:59.500"));
        assert!(vtt.contains("01:00:00.500"));
    }

    #[test]
    fn live_job_shares_exclusion_and_cancellation() {
        let state = AsrState::default();
        let live = begin_live_job(&state, "live-1").unwrap();
        assert!(begin_job(&state, "batch-1").is_err());
        let cancelled = live.cancelled();
        cancelled.store(true, Ordering::Relaxed);
        assert!(check_cancelled(&live.guard.cancelled).is_err());
        drop(live);
        assert!(begin_job(&state, "batch-1").is_ok());
        assert!(begin_live_job(&state, "invalid id").is_err());
    }

    #[test]
    fn cancelled_job_is_released_only_when_guard_drops() {
        let state = AsrState::default();
        let guard = begin_job(&state, "one").unwrap();
        guard.cancelled.store(true, Ordering::Relaxed);
        assert!(check_cancelled(&guard.cancelled).is_err());
        assert!(begin_job(&state, "two").is_err());
        drop(guard);
        assert!(begin_job(&state, "two").is_ok());
    }

    fn sample_words() -> Vec<WordInfo> {
        vec![
            WordInfo::new("Да,", 0.3, 0.51, 0.9, None),
            WordInfo::new("да,", 0.95, 1.15, 0.9, None),
            WordInfo::new("в", 2.1, 2.2, 0.9, None),
            WordInfo::new("пять", 2.2, 2.5, 0.9, None),
        ]
    }

    fn result_without_diarization() -> ProcessedFile {
        ProcessedFile::Regular {
            transcription: TranscribeResult {
                text: "Да, да, в пять".into(),
                words: sample_words(),
                duration_s: 2.55,
                confidence: None,
            },
            segments: None,
            diarized_text: None,
        }
    }

    #[test]
    fn timing_segments_cover_regular_result_without_diarization() {
        let processed = result_without_diarization();
        let duration_ms = timing_duration_ms(&processed, None);
        assert_eq!(duration_ms, 2550);
        let sources = timing_segments(&processed, duration_ms);
        assert_eq!(sources.len(), 2);
        assert_eq!(sources[0].text, "Да, да,");
        assert_eq!((sources[0].start_ms, sources[0].end_ms), (300, 1150));
        assert!(sources[0].speaker.is_none());
        assert_eq!(sources[0].words.len(), 2);
        assert_eq!(sources[1].text, "в пять");
        assert_eq!((sources[1].start_ms, sources[1].end_ms), (2100, 2500));
        assert!(sources[1].speaker.is_none());

        let _guard = crate::transcript::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::transcript::register_batch(vec![crate::transcript::ResultSource {
            file_id: "timing-regular".into(),
            path: PathBuf::from("/tmp/regular.wav"),
            duration_ms,
            segments: sources,
            languages: Vec::new(),
        }]);
        let page = crate::transcript::get_transcript_page("timing-regular".into(), None, None).unwrap();
        assert!(page.available);
        assert_eq!(page.total, 2);
        assert_eq!(page.duration_ms, 2550);
        assert_eq!(page.segments[0].id, 0);
        assert_eq!(page.segments[1].id, 1);
        assert_eq!((page.segments[0].words[0].from_utf16, page.segments[0].words[0].to_utf16), (0, 3));
        assert_eq!(page.segments[0].words[1].start_ms, 950);
        assert_eq!(page.segments[1].words[1].to_utf16, 6);
        crate::transcript::remove("timing-regular");
    }

    #[test]
    fn timing_segments_keep_diarized_speakers_even_when_unknown() {
        let words = vec![
            WordInfo::new("before", 0.0, 0.5, 0.9, Some(0)),
            WordInfo::new("unknown", 1.0, 1.5, 0.9, None),
        ];
        let segments = export::to_transcript_segments(&words);
        let processed = ProcessedFile::Regular {
            transcription: TranscribeResult { text: "before unknown".into(), words, duration_s: 2.0, confidence: None },
            segments: Some(segments),
            diarized_text: Some("diarized".into()),
        };
        let sources = timing_segments(&processed, 2000);
        assert_eq!(sources.len(), 2);
        assert_eq!(sources[0].speaker.as_deref(), Some("SPEAKER_0"));
        assert_eq!(sources[1].speaker.as_deref(), Some("SPEAKER_UNKNOWN"));
        assert_eq!(sources[0].words.len(), 1);
        assert_eq!(sources[1].start_ms, 1000);
    }

    #[test]
    fn timing_segments_fall_back_to_text_without_words() {
        let processed = ProcessedFile::Regular {
            transcription: TranscribeResult { text: "только текст".into(), words: Vec::new(), duration_s: 3.0, confidence: None },
            segments: None,
            diarized_text: None,
        };
        let sources = timing_segments(&processed, 3000);
        assert_eq!(sources.len(), 1);
        assert_eq!(sources[0].text, "только текст");
        assert_eq!((sources[0].start_ms, sources[0].end_ms), (0, 3000));
        assert!(sources[0].words.is_empty());
        assert_eq!(timing_duration_ms(&processed, Some(4.5)), 3000);
    }

    #[test]
    fn timing_duration_falls_back_to_probed_seconds() {
        let mut processed = result_without_diarization();
        if let ProcessedFile::Regular { transcription, .. } = &mut processed {
            transcription.duration_s = 0.0;
        }
        assert_eq!(timing_duration_ms(&processed, Some(4.5)), 4500);
        assert_eq!(timing_duration_ms(&processed, None), 0);
    }

    #[cfg(any(target_os = "linux", target_os = "windows"))]
    #[test]
    fn timing_segments_cover_long_diarized_segments_with_all_statuses() {
        let words = vec![
            WordInfo::new("known", 1801.0, 1802.0, 0.9, None),
            WordInfo::new("unknown", 1802.0, 1803.0, 0.9, None),
            WordInfo::new("overlap", 1803.0, 1804.0, 0.9, None),
        ];
        let segments = vec![
            long_diarization::TaggedSegment {
                segment: Segment { start: 1801.0, end: 1802.0, text: "known".into(), words: vec![words[0].clone()], speaker: Some(7) },
                speaker_status: long_diarization::SpeakerStatus::Known(7),
            },
            long_diarization::TaggedSegment {
                segment: Segment { start: 1802.0, end: 1803.0, text: "unknown".into(), words: vec![words[1].clone()], speaker: None },
                speaker_status: long_diarization::SpeakerStatus::Unknown,
            },
            long_diarization::TaggedSegment {
                segment: Segment { start: 1803.0, end: 1804.0, text: "overlap".into(), words: vec![words[2].clone()], speaker: Some(7) },
                speaker_status: long_diarization::SpeakerStatus::Overlap,
            },
        ];
        let processed = ProcessedFile::Long(long_diarization::LongResult {
            transcription: TranscribeResult { text: "known unknown overlap".into(), words, duration_s: 1804.0, confidence: None },
            segments,
            transcript: "long".into(),
            statuses: vec![
                long_diarization::SpeakerStatus::Known(7),
                long_diarization::SpeakerStatus::Unknown,
                long_diarization::SpeakerStatus::Overlap,
            ],
        });
        let duration_ms = timing_duration_ms(&processed, None);
        assert_eq!(duration_ms, 1_804_000);
        let sources = timing_segments(&processed, duration_ms);
        assert_eq!(sources.len(), 3);
        assert_eq!(sources[0].speaker.as_deref(), Some("SPEAKER_7"));
        assert_eq!(sources[1].speaker.as_deref(), Some("SPEAKER_UNKNOWN"));
        assert_eq!(sources[2].speaker.as_deref(), Some("SPEAKER_OVERLAP"));
        assert_eq!((sources[0].start_ms, sources[0].end_ms), (1_801_000, 1_802_000));
        assert_eq!(sources[2].words.len(), 1);
    }

    #[test]
    fn live_registration_is_visible_to_pages_and_removable() {
        let _guard = crate::transcript::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let words = vec![WordInfo::new("Да,", 0.3, 0.51, 0.9, None), WordInfo::new("да,", 0.95, 1.15, 0.9, None)];
        register_live_recording("live-asr".into(), "/tmp/live-asr.wav".into(), 2000, "Да, да,".into(), words).unwrap();
        let source = crate::transcript::source("live-asr").unwrap();
        assert_eq!(source.path, PathBuf::from("/tmp/live-asr.wav"));
        assert_eq!(source.duration_ms, 2000);
        let page = crate::transcript::get_transcript_page("live-asr".into(), None, None).unwrap();
        assert!(page.available);
        assert_eq!(page.segments[0].words.len(), 2);
        assert_eq!(page.segments[0].end_ms, 1150);
        assert!(unregister_recording("live-asr"));
        assert!(!unregister_recording("live-asr"));
        assert!(crate::transcript::get_transcript_page("live-asr".into(), None, None).is_err());
    }
}
