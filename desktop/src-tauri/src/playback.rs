//! Audio playback of the opened transcript's source file.
//!
//! Decoding is done in Rust (WAV through hound at its native rate, everything
//! else through the bundled gigastt decoder), resampled once to 16 kHz mono,
//! and sent to the default output device through CPAL. A single worker thread
//! owns the CPAL stream (streams are not portable between threads) and is also
//! the only place that emits `playback-position` events, so an event for a
//! replaced file can never be produced after the replacement was announced.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, SampleFormat, SizedSample, StreamConfig};
use serde::Serialize;
use tauri::{AppHandle, Emitter, State};

use crate::media_import::{self, MediaImportState};

const SOURCE_RATE: u32 = 16_000;
const POSITION_INTERVAL: Duration = Duration::from_millis(100);
const WORKER_IDLE: Duration = Duration::from_millis(500);
const UNKNOWN_SOURCE: &str = "Источник воспроизведения не открыт";
const MISSING_SOURCE: &str = "Исходник недоступен: файл не найден или перемещён";

/// Payload of the `playback-position` event.
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct PlaybackPosition {
    pub file_id: String,
    pub position_ms: u64,
    pub state: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

#[derive(Debug)]
struct Decoded {
    samples: Arc<Vec<f32>>,
    duration_ms: u64,
}

struct Source {
    path: PathBuf,
    decoded: Mutex<Option<Arc<Decoded>>>,
}

impl Source {
    fn new(path: PathBuf) -> Self {
        Self { path, decoded: Mutex::new(None) }
    }

    /// Returns cached PCM or decodes the file. Caller holds no other lock.
    fn decoded(&self) -> Result<Arc<Decoded>, String> {
        let mut slot = self.decoded.lock().map_err(|_| "Не удалось открыть источник воспроизведения")?;
        if let Some(decoded) = slot.as_ref() {
            return Ok(decoded.clone());
        }
        if !self.path.is_file() {
            return Err(MISSING_SOURCE.into());
        }
        let decoded = Arc::new(decode_source(&self.path)?);
        *slot = Some(decoded.clone());
        Ok(decoded)
    }
}

type Cache = Arc<Mutex<HashMap<String, Arc<Source>>>>;

/// Decodes WAV at its native rate through hound and falls back to the bundled
/// decoder for WAV variants hound cannot read. Everything is mono 16 kHz.
fn decode_source(path: &Path) -> Result<Decoded, String> {
    let is_wav = path
        .extension()
        .and_then(|ext| ext.to_str())
        .is_some_and(|ext| ext.eq_ignore_ascii_case("wav") || ext.eq_ignore_ascii_case("wave"));
    let samples = match is_wav.then(|| decode_wav(path)) {
        Some(Ok(samples)) => samples,
        _ => decode_bundled(path)?,
    };
    if samples.is_empty() {
        return Err("Аудиофайл пуст или не содержит звука".into());
    }
    let duration_ms = samples.len() as u64 * 1000 / SOURCE_RATE as u64;
    Ok(Decoded { samples: Arc::new(samples), duration_ms })
}

fn decode_bundled(path: &Path) -> Result<Vec<f32>, String> {
    let text = path.to_str().ok_or("Недопустимый путь к аудиофайлу")?;
    gigastt_core::inference::audio::decode_audio_file(text)
        .map_err(|_| "Не удалось декодировать аудио для воспроизведения".to_string())
}

fn decode_wav(path: &Path) -> Result<Vec<f32>, String> {
    let mut reader = hound::WavReader::open(path).map_err(|error| error.to_string())?;
    let spec = reader.spec();
    if spec.channels == 0 || spec.sample_rate == 0 {
        return Err("Некорректный WAV-файл".into());
    }
    let channels = spec.channels as usize;
    let mono: Vec<f32> = match spec.sample_format {
        hound::SampleFormat::Float => {
            let values: Result<Vec<f32>, _> = reader.samples::<f32>().collect();
            mix_down(&values.map_err(|error| error.to_string())?, channels)
        }
        hound::SampleFormat::Int => {
            let scale = match spec.bits_per_sample {
                1..=8 => 1.0 / 128.0,
                9..=16 => 1.0 / 32_768.0,
                17..=24 => 1.0 / 8_388_608.0,
                _ => 1.0 / 2_147_483_648.0,
            };
            let values: Result<Vec<i32>, _> = reader.samples::<i32>().collect();
            let scaled: Vec<f32> = values
                .map_err(|error| error.to_string())?
                .into_iter()
                .map(|sample| (sample as f32 * scale).clamp(-1.0, 1.0))
                .collect();
            mix_down(&scaled, channels)
        }
    };
    if spec.sample_rate == SOURCE_RATE {
        Ok(mono)
    } else {
        Ok(resample(&mono, spec.sample_rate))
    }
}

fn mix_down(interleaved: &[f32], channels: usize) -> Vec<f32> {
    interleaved
        .chunks(channels)
        .map(|frame| frame.iter().sum::<f32>() / channels as f32)
        .collect()
}

/// Linear interpolation to 16 kHz mono. Playback position accuracy, not
/// resampling fidelity, is what matters here.
fn resample(samples: &[f32], input_rate: u32) -> Vec<f32> {
    if samples.is_empty() || input_rate == 0 || input_rate == SOURCE_RATE {
        return samples.to_vec();
    }
    let out_len = (samples.len() as u64 * SOURCE_RATE as u64 / input_rate as u64) as usize;
    let rate = input_rate as u64;
    let step = SOURCE_RATE as u64;
    let mut out = Vec::with_capacity(out_len);
    for index in 0..out_len {
        let position = index as u64 * rate;
        let base = (position / step) as usize;
        let fraction = (position % step) as f32 / step as f32;
        let first = samples.get(base).copied().unwrap_or(0.0);
        let second = samples.get(base + 1).copied().unwrap_or(first);
        out.push(first + (second - first) * fraction);
    }
    out
}

/// Shared clock between the audio callback and the worker thread.
struct StreamControl {
    cursor: AtomicU64,
    paused: AtomicBool,
    failed: AtomicBool,
}

impl StreamControl {
    fn new() -> Self {
        Self { cursor: AtomicU64::new(0), paused: AtomicBool::new(false), failed: AtomicBool::new(false) }
    }
}

/// Everything the audio callback needs; holds no locks.
#[derive(Clone)]
struct PlayPlan {
    samples: Arc<Vec<f32>>,
    start_sample: usize,
    end_sample: usize,
    control: Arc<StreamControl>,
}

trait OutputBackend {
    type Stream;
    /// Starts the stream and returns it together with the device output rate.
    fn start(&self, plan: PlayPlan) -> Result<(Self::Stream, u32), String>;
}

struct CpalBackend;

impl CpalBackend {
    fn device() -> Result<(cpal::Device, cpal::SupportedStreamConfig), String> {
        let host = cpal::default_host();
        let device = host.default_output_device().ok_or("Не найдено устройство вывода звука")?;
        let supported = device.default_output_config().map_err(|_| "Не удалось получить параметры устройства вывода")?;
        Ok((device, supported))
    }
}

impl OutputBackend for CpalBackend {
    type Stream = cpal::Stream;

    fn start(&self, plan: PlayPlan) -> Result<(cpal::Stream, u32), String> {
        let (device, supported) = Self::device()?;
        let format = supported.sample_format();
        let config: StreamConfig = supported.into();
        let rate = config.sample_rate.0;
        let stream = match format {
            SampleFormat::F32 => build_stream::<f32>(&device, &config, plan),
            SampleFormat::F64 => build_stream::<f64>(&device, &config, plan),
            SampleFormat::I8 => build_stream::<i8>(&device, &config, plan),
            SampleFormat::I16 => build_stream::<i16>(&device, &config, plan),
            SampleFormat::I32 => build_stream::<i32>(&device, &config, plan),
            SampleFormat::I64 => build_stream::<i64>(&device, &config, plan),
            SampleFormat::U8 => build_stream::<u8>(&device, &config, plan),
            SampleFormat::U16 => build_stream::<u16>(&device, &config, plan),
            SampleFormat::U32 => build_stream::<u32>(&device, &config, plan),
            SampleFormat::U64 => build_stream::<u64>(&device, &config, plan),
            _ => return Err("Формат устройства вывода не поддерживается".into()),
        }?;
        stream.play().map_err(|_| "Не удалось запустить воспроизведение")?;
        Ok((stream, rate))
    }
}

fn build_stream<T>(
    device: &cpal::Device,
    config: &StreamConfig,
    plan: PlayPlan,
) -> Result<cpal::Stream, String>
where
    T: SizedSample + FromSample<f32>,
{
    let channels = config.channels as usize;
    if channels == 0 || config.sample_rate.0 == 0 {
        return Err("Некорректные параметры устройства вывода".into());
    }
    let ratio = SOURCE_RATE as f64 / config.sample_rate.0 as f64;
    let samples = plan.samples;
    let start_sample = plan.start_sample;
    let end_sample = plan.end_sample;
    let control = plan.control;
    let error_flag = control.clone();
    device
        .build_output_stream::<T, _, _>(
            config,
            move |data: &mut [T], _| {
                let samples = &samples[..end_sample];
                let paused = control.paused.load(Ordering::Relaxed);
                let mut cursor = control.cursor.load(Ordering::Relaxed);
                for frame in data.chunks_mut(channels) {
                    let value = if paused {
                        0.0
                    } else {
                        let position = start_sample as f64 + cursor as f64 * ratio;
                        let base = position.floor() as usize;
                        match samples.get(base) {
                            None => 0.0,
                            Some(&first) => {
                                let fraction = (position - base as f64) as f32;
                                let second = samples.get(base + 1).copied().unwrap_or(first);
                                cursor += 1;
                                first + (second - first) * fraction
                            }
                        }
                    };
                    for slot in frame.iter_mut() {
                        *slot = T::from_sample(value);
                    }
                }
                control.cursor.store(cursor, Ordering::Relaxed);
            },
            move |_| {
                error_flag.failed.store(true, Ordering::Relaxed);
            },
            None,
        )
        .map_err(|_| "Не удалось открыть устройство воспроизведения".to_string())
}

type Reply = mpsc::SyncSender<Result<(), String>>;

enum Command {
    Play { file_id: String, path: PathBuf, duration_ms: u64, position_ms: u64, end_ms: Option<u64>, reply: Option<Reply> },
    Pause { reply: Option<Reply> },
    Stop { reply: Option<Reply> },
    Forget { file_id: String, reply: Option<Reply> },
    Shutdown,
}

#[cfg(test)]
type EmitHook = Box<dyn Fn(PlaybackPosition) + Send + Sync>;

struct Events {
    app: Mutex<Option<AppHandle>>,
    #[cfg(test)]
    test_emit: Mutex<Option<EmitHook>>,
}

impl Events {
    fn new() -> Self {
        Self {
            app: Mutex::new(None),
            #[cfg(test)]
            test_emit: Mutex::new(None),
        }
    }

    fn emit(&self, payload: PlaybackPosition) {
        #[cfg(test)]
        if let Ok(slot) = self.test_emit.lock() {
            if let Some(hook) = slot.as_ref() {
                hook(payload);
                return;
            }
        }
        let app = self.app.lock().ok().and_then(|guard| guard.clone());
        if let Some(app) = app {
            let _ = app.emit("playback-position", payload);
        }
    }
}

struct Active<S> {
    file_id: String,
    start_ms: u64,
    duration_ms: u64,
    rate: u32,
    total_frames: u64,
    control: Arc<StreamControl>,
    _stream: S,
}

impl<S> Active<S> {
    fn position_ms(&self) -> u64 {
        let offset = self.control.cursor.load(Ordering::Relaxed) * 1000 / self.rate.max(1) as u64;
        (self.start_ms + offset).min(self.duration_ms)
    }

    fn is_paused(&self) -> bool {
        self.control.paused.load(Ordering::Relaxed)
    }
}

fn source_for(cache: &Cache, file_id: &str, path: &Path) -> Result<Arc<Source>, String> {
    let mut map = cache.lock().map_err(|_| "Не удалось открыть список источников")?;
    // Only the source being played stays decoded in memory.
    map.retain(|key, _| key == file_id);
    if let Some(source) = map.get(file_id) {
        if source.path == path {
            return Ok(source.clone());
        }
    }
    let source = Arc::new(Source::new(path.to_owned()));
    map.insert(file_id.to_owned(), source.clone());
    Ok(source)
}

fn stop_active<S>(active: &mut Option<Active<S>>, events: &Events, state: &'static str) {
    let Some(stream) = active.take() else { return };
    let file_id = stream.file_id.clone();
    let position_ms = stream.position_ms();
    events.emit(PlaybackPosition { file_id, position_ms, state, error: None });
}

fn tick<S>(active: &mut Option<Active<S>>, events: &Events) {
    let Some(current) = active.as_ref() else { return };
    let reached_end = current.control.cursor.load(Ordering::Relaxed) >= current.total_frames;
    let failed = current.control.failed.load(Ordering::Relaxed);
    if reached_end || failed {
        let file_id = current.file_id.clone();
        let position_ms = if failed { current.position_ms() } else { current.duration_ms };
        *active = None;
        events.emit(PlaybackPosition {
            file_id, position_ms,
            state: if failed { "error" } else { "ended" },
            error: failed.then(|| "Связь с устройством вывода звука потеряна".into()),
        });
        return;
    }
    if !current.is_paused() {
        events.emit(PlaybackPosition { file_id: current.file_id.clone(), position_ms: current.position_ms(), state: "playing", error: None });
    }
}

fn start_play<B: OutputBackend>(
    backend: &B,
    cache: &Cache,
    file_id: &str,
    path: PathBuf,
    duration_ms: u64,
    position_ms: u64,
    end_ms: Option<u64>,
) -> Result<Active<B::Stream>, String> {
    let source = source_for(cache, file_id, &path)?;
    let decoded = source.decoded()?;
    let total_ms = if duration_ms > 0 { duration_ms } else { decoded.duration_ms };
    let total_ms = end_ms.map_or(total_ms, |end| end.min(total_ms));
    let position_ms = position_ms.min(total_ms);
    let sample_at = |ms: u64| (ms as usize).saturating_mul(SOURCE_RATE as usize / 1000).min(decoded.samples.len());
    let start_sample = sample_at(position_ms);
    let end_sample = end_ms.map_or(decoded.samples.len(), |_| sample_at(total_ms));
    let remaining = end_sample - start_sample;
    let plan = PlayPlan {
        samples: decoded.samples.clone(),
        start_sample,
        end_sample,
        control: Arc::new(StreamControl::new()),
    };
    let control = plan.control.clone();
    match backend.start(plan) {
        Ok((stream, rate)) => {
            let total_frames = (remaining as u64 * rate as u64).div_ceil(SOURCE_RATE as u64);
            Ok(Active {
                file_id: file_id.to_owned(),
                start_ms: position_ms,
                duration_ms: total_ms,
                rate,
                total_frames,
                control,
                _stream: stream,
            })
        }
        Err(error) => Err(error),
    }
}

fn run_worker<B: OutputBackend>(receiver: mpsc::Receiver<Command>, cache: Cache, events: Arc<Events>, backend: B) {
    let mut active: Option<Active<B::Stream>> = None;
    loop {
        let timeout = match active.as_ref() {
            Some(current) if !current.is_paused() => POSITION_INTERVAL,
            _ => WORKER_IDLE,
        };
        let command = match receiver.recv_timeout(timeout) {
            Ok(command) => Some(command),
            Err(mpsc::RecvTimeoutError::Timeout) => None,
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        };
        let mut result = Ok(());
        match command {
            Some(Command::Play { file_id, path, duration_ms, position_ms, end_ms, reply }) => {
                stop_active(&mut active, &events, "stopped");
                match start_play(&backend, &cache, &file_id, path, duration_ms, position_ms, end_ms) {
                    Ok(stream) => {
                        let position = stream.position_ms();
                        active = Some(stream);
                        events.emit(PlaybackPosition { file_id, position_ms: position, state: "playing", error: None });
                    }
                    Err(error) => {
                        let position = position_ms.min(duration_ms);
                        events.emit(PlaybackPosition { file_id, position_ms: position, state: "error", error: Some(error.clone()) });
                        result = Err(error);
                    }
                }
                reply_one(reply, result);
            }
            Some(Command::Pause { reply }) => {
                if let Some(current) = active.as_ref() {
                    current.control.paused.store(true, Ordering::Relaxed);
                    events.emit(PlaybackPosition { file_id: current.file_id.clone(), position_ms: current.position_ms(), state: "paused", error: None });
                }
                reply_one(reply, Ok(()));
            }
            Some(Command::Stop { reply }) => {
                stop_active(&mut active, &events, "stopped");
                reply_one(reply, Ok(()));
            }
            Some(Command::Forget { file_id, reply }) => {
                if active.as_ref().is_some_and(|current| current.file_id == file_id) {
                    stop_active(&mut active, &events, "stopped");
                }
                if let Ok(mut map) = cache.lock() {
                    map.remove(&file_id);
                }
                reply_one(reply, Ok(()));
            }
            Some(Command::Shutdown) => break,
            None => {}
        }
        tick(&mut active, &events);
    }
}

fn reply_one(reply: Option<Reply>, result: Result<(), String>) {
    if let Some(reply) = reply {
        let _ = reply.send(result);
    }
}

fn spawn_worker<B: OutputBackend + Send + 'static>(
    cache: Cache,
    events: Arc<Events>,
    backend: B,
) -> Result<(mpsc::Sender<Command>, JoinHandle<()>), String> {
    let (sender, receiver) = mpsc::channel();
    let handle = thread::Builder::new()
        .name("audio-playback".into())
        .spawn(move || run_worker::<B>(receiver, cache, events, backend))
        .map_err(|_| "Не удалось запустить поток воспроизведения".to_string())?;
    Ok((sender, handle))
}

struct Inner {
    cache: Cache,
    events: Arc<Events>,
    tx: Mutex<Option<mpsc::Sender<Command>>>,
    join: Mutex<Option<JoinHandle<()>>>,
}

impl Inner {
    fn new() -> Self {
        Self {
            cache: Arc::new(Mutex::new(HashMap::new())),
            events: Arc::new(Events::new()),
            tx: Mutex::new(None),
            join: Mutex::new(None),
        }
    }

    fn attach(&self, app: &AppHandle) {
        if let Ok(mut slot) = self.events.app.lock() {
            *slot = Some(app.clone());
        }
    }

    fn ensure_worker(&self) -> Result<mpsc::Sender<Command>, String> {
        let mut tx = self.tx.lock().map_err(|_| "Плеер недоступен")?;
        if let Some(sender) = tx.as_ref() {
            return Ok(sender.clone());
        }
        let (sender, handle) = spawn_worker(self.cache.clone(), self.events.clone(), CpalBackend)?;
        if let Ok(mut join) = self.join.lock() {
            *join = Some(handle);
        }
        *tx = Some(sender.clone());
        Ok(sender)
    }

    fn request(&self, make: impl FnOnce(Reply) -> Command) -> Result<(), String> {
        let sender = self.ensure_worker()?;
        let (reply, response) = mpsc::sync_channel(1);
        sender.send(make(reply)).map_err(|_| "Плеер недоступен".to_string())?;
        response.recv().unwrap_or_else(|_| Err("Плеер не ответил".into()))
    }

    fn play(&self, file_id: &str, position_ms: u64, end_ms: Option<u64>) -> Result<(), String> {
        if end_ms.is_some_and(|end| end <= position_ms) { return Err("Пустой фрагмент".into()); }
        let source = crate::transcript::verified_source(file_id)?;
        self.request(|reply| Command::Play {
            file_id: file_id.to_owned(),
            path: source.path,
            duration_ms: source.duration_ms,
            position_ms,
            end_ms,
            reply: Some(reply),
        })
    }

    fn pause(&self) -> Result<(), String> {
        self.request(|reply| Command::Pause { reply: Some(reply) })
    }

    fn stop(&self) -> Result<(), String> {
        self.request(|reply| Command::Stop { reply: Some(reply) })
    }

    fn forget(&self, file_id: &str) -> Result<(), String> {
        if self.tx.lock().map_err(|_| "Плеер недоступен")?.is_none() {
            if let Ok(mut cache) = self.cache.lock() {
                cache.remove(file_id);
            }
            return Ok(());
        }
        self.request(|reply| Command::Forget { file_id: file_id.to_owned(), reply: Some(reply) })
    }

    fn shutdown(&self) {
        let sender = self.tx.lock().ok().and_then(|mut slot| slot.take());
        if let Some(sender) = sender {
            let _ = sender.send(Command::Shutdown);
        }
        if let Some(handle) = self.join.lock().ok().and_then(|mut slot| slot.take()) {
            let _ = handle.join();
        }
        // The app handle owns this state through Tauri; drop it so the
        // state is not kept alive past shutdown.
        if let Ok(mut slot) = self.events.app.lock() {
            *slot = None;
        }
    }
}

/// Managed Tauri state for transcript playback.
#[derive(Default)]
pub struct PlaybackState {
    inner: Arc<Inner>,
}

impl PlaybackState {
    pub(crate) fn shutdown(&self) {
        self.inner.shutdown();
    }
}

impl Drop for PlaybackState {
    fn drop(&mut self) {
        self.inner.shutdown();
    }
}

impl Default for Inner {
    fn default() -> Self {
        Inner::new()
    }
}

// Commands block on the playback worker and on decoding; they must not run on
// the Tauri main thread.
#[tauri::command(async)]
pub fn play_at(app: AppHandle, state: State<'_, PlaybackState>, file_id: String, position_ms: u64, end_ms: Option<u64>) -> Result<(), String> {
    state.inner.attach(&app);
    state.inner.play(&file_id, position_ms, end_ms)
}

#[tauri::command(async)]
pub fn pause_playback(app: AppHandle, state: State<'_, PlaybackState>) -> Result<(), String> {
    state.inner.attach(&app);
    state.inner.pause()
}

#[tauri::command(async)]
pub fn stop_playback(app: AppHandle, state: State<'_, PlaybackState>) -> Result<(), String> {
    state.inner.attach(&app);
    state.inner.stop()
}

#[tauri::command(async)]
pub fn rebind_playback_source(
    app: AppHandle,
    state: State<'_, PlaybackState>,
    media: State<'_, MediaImportState>,
    video: State<'_, crate::result_video::VideoState>,
    file_id: String,
    path: String,
) -> Result<(), String> {
    state.inner.attach(&app);
    let new_path = PathBuf::from(&path);
    let old_path = crate::transcript::source(&file_id).map(|source| source.path);
    crate::transcript::rebind(&file_id, &new_path)?;
    video.revoke(&file_id, None);
    state.inner.forget(&file_id)?;
    if let Some(old_path) = old_path {
        if old_path != new_path {
            media_import::release_retained(&media, &old_path);
        }
    }
    Ok(())
}

#[tauri::command(async)]
pub fn close_playback(
    app: AppHandle,
    state: State<'_, PlaybackState>,
    media: State<'_, MediaImportState>,
    video: State<'_, crate::result_video::VideoState>,
    file_id: String,
    discard: Option<bool>,
) -> Result<(), String> {
    state.inner.attach(&app);
    let source = crate::transcript::source(&file_id).ok_or(UNKNOWN_SOURCE)?;
    video.revoke(&file_id, None);
    state.inner.forget(&file_id)?;
    media_import::release_retained(&media, &source.path);
    if discard.unwrap_or(false) {
        crate::transcript::remove(&file_id);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex as StdMutex;
    use std::time::Instant;

    #[derive(Clone)]
    struct FakeBackend {
        plans: Arc<StdMutex<Vec<PlayPlan>>>,
    }

    impl FakeBackend {
        fn new() -> Self {
            Self { plans: Arc::new(StdMutex::new(Vec::new())) }
        }

        fn last(&self) -> PlayPlan {
            self.plans.lock().unwrap().last().cloned().expect("no playback started")
        }

        fn count(&self) -> usize {
            self.plans.lock().unwrap().len()
        }
    }

    impl OutputBackend for FakeBackend {
        type Stream = ();
        fn start(&self, plan: PlayPlan) -> Result<((), u32), String> {
            self.plans.lock().unwrap().push(plan);
            Ok(((), SOURCE_RATE))
        }
    }

    struct Harness {
        sender: mpsc::Sender<Command>,
        events: Arc<StdMutex<Vec<PlaybackPosition>>>,
        cache: Cache,
        backend: FakeBackend,
        handle: Option<JoinHandle<()>>,
    }

    impl Harness {
        fn new() -> Self {
            let cache: Cache = Arc::new(Mutex::new(HashMap::new()));
            let events = Arc::new(StdMutex::new(Vec::new()));
            let backend = FakeBackend::new();
            let shared = events.clone();
            let event_sink = Arc::new(Events::new());
            *event_sink.test_emit.lock().unwrap() = Some(Box::new(move |payload| shared.lock().unwrap().push(payload)));
            let (sender, handle) = spawn_worker(cache.clone(), event_sink, backend.clone()).unwrap();
            Self { sender, events, cache, backend, handle: Some(handle) }
        }

        fn send(&self, command: Command) -> Result<(), String> {
            self.sender.send(command).map_err(|_| "worker gone".to_string())?;
            Ok(())
        }

        fn play(&self, file_id: &str, path: &Path, duration_ms: u64, position_ms: u64) -> Result<(), String> {
            let (reply, response) = mpsc::sync_channel(1);
            self.send(Command::Play {
                file_id: file_id.into(),
                path: path.to_owned(),
                duration_ms,
                position_ms,
                end_ms: None,
                reply: Some(reply),
            })?;
            response.recv().unwrap_or_else(|_| Err("no reply".into()))
        }

        fn call(&self, make: impl FnOnce(Reply) -> Command) -> Result<(), String> {
            let (reply, response) = mpsc::sync_channel(1);
            self.send(make(reply))?;
            response.recv().unwrap_or_else(|_| Err("no reply".into()))
        }

        fn wait_for(&self, predicate: impl Fn(&PlaybackPosition) -> bool) -> PlaybackPosition {
            let deadline = Instant::now() + Duration::from_secs(3);
            loop {
                if let Some(found) = self.events.lock().unwrap().iter().find(|event| predicate(event)).cloned() {
                    return found;
                }
                assert!(Instant::now() < deadline, "event not emitted in time: {:?}", self.events.lock().unwrap());
                thread::sleep(Duration::from_millis(5));
            }
        }

        fn snapshot(&self) -> Vec<PlaybackPosition> {
            self.events.lock().unwrap().clone()
        }
    }

    impl Drop for Harness {
        fn drop(&mut self) {
            let _ = self.sender.send(Command::Shutdown);
            if let Some(handle) = self.handle.take() {
                let _ = handle.join();
            }
        }
    }

    fn write_wav(name: &str, rate: u32, channels: u16, seconds: f32) -> (tempfile::TempDir, PathBuf) {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join(name);
        let frames = (rate as f32 * seconds) as usize;
        let spec = hound::WavSpec {
            channels,
            sample_rate: rate,
            bits_per_sample: 16,
            sample_format: hound::SampleFormat::Int,
        };
        let mut writer = hound::WavWriter::create(&path, spec).unwrap();
        for frame in 0..frames {
            let value = ((frame as f32 / rate as f32 * 440.0 * std::f32::consts::TAU).sin() * 8000.0) as i16;
            for _ in 0..channels {
                writer.write_sample(value).unwrap();
            }
        }
        writer.finalize().unwrap();
        (dir, path)
    }

    #[test]
    fn decodes_wav_at_16k_without_resampling() {
        let (_dir, path) = write_wav("a.wav", 16_000, 1, 0.5);
        let decoded = decode_source(&path).unwrap();
        assert_eq!(decoded.samples.len(), 8000);
        assert_eq!(decoded.duration_ms, 500);
        assert!(decoded.samples.iter().all(|sample| sample.abs() <= 1.0));
    }

    #[test]
    fn resamples_and_mixes_stereo_wav() {
        let (_dir, path) = write_wav("b.wav", 48_000, 2, 0.5);
        let decoded = decode_source(&path).unwrap();
        assert_eq!(decoded.samples.len(), 8000);
        assert!((decoded.duration_ms as i64 - 500).abs() <= 1);
    }

    #[test]
    fn missing_source_reports_unavailable_file() {
        let dir = tempfile::tempdir().unwrap();
        let source = Source::new(dir.path().join("gone.wav"));
        assert_eq!(source.decoded().unwrap_err(), MISSING_SOURCE);
    }

    #[test]
    fn source_caches_decoded_pcm() {
        let (_dir, path) = write_wav("c.wav", 16_000, 1, 0.25);
        let source = Source::new(path);
        let first = source.decoded().unwrap();
        let second = source.decoded().unwrap();
        assert!(Arc::ptr_eq(&first, &second));
        assert_eq!(first.samples.len(), 4000);
    }

    #[test]
    fn play_pause_stop_report_positions_for_the_same_file() {
        let (_dir, path) = write_wav("d.wav", 16_000, 1, 2.0);
        let harness = Harness::new();
        harness.play("file-a", &path, 2000, 500).unwrap();

        let started = harness.wait_for(|event| event.state == "playing");
        assert_eq!(started.file_id, "file-a");
        assert_eq!(started.position_ms, 500);

        let plan = harness.backend.last();
        assert_eq!(plan.start_sample, 8000);
        plan.control.cursor.store(SOURCE_RATE as u64, Ordering::Relaxed);
        harness.wait_for(|event| event.state == "playing" && event.position_ms == 1500);

        harness.call(|reply| Command::Pause { reply: Some(reply) }).unwrap();
        let paused = harness.wait_for(|event| event.state == "paused");
        assert_eq!(paused.file_id, "file-a");
        assert_eq!(paused.position_ms, 1500);
        assert!(plan.control.paused.load(Ordering::Relaxed));

        harness.call(|reply| Command::Stop { reply: Some(reply) }).unwrap();
        let stopped = harness.wait_for(|event| event.state == "stopped");
        assert_eq!(stopped.file_id, "file-a");
        assert_eq!(stopped.position_ms, 1500);
    }

    #[test]
    fn switching_files_never_emits_events_for_the_previous_file() {
        let (_dir_a, path_a) = write_wav("a.wav", 16_000, 1, 1.0);
        let (_dir_b, path_b) = write_wav("b.wav", 16_000, 1, 1.0);
        let harness = Harness::new();
        harness.play("file-a", &path_a, 1000, 0).unwrap();
        harness.wait_for(|event| event.file_id == "file-a" && event.state == "playing");
        harness.play("file-b", &path_b, 1000, 0).unwrap();
        let switch_index = harness
            .snapshot()
            .iter()
            .position(|event| event.file_id == "file-b" && event.state == "playing")
            .expect("second file started");
        harness.backend.last().control.cursor.store(16000, Ordering::Relaxed);
        let ended = harness.wait_for(|event| event.state == "ended");
        assert_eq!(ended.file_id, "file-b");
        let snapshot = harness.snapshot();
        assert!(snapshot[switch_index..].iter().all(|event| event.file_id == "file-b"));
        assert!(snapshot.iter().any(|event| event.file_id == "file-a" && event.state == "stopped"));
    }

    #[test]
    fn selected_audio_ends_at_the_exclusive_sample_and_never_plays_the_tail() {
        let (_dir, path) = write_wav("selection.wav", 16_000, 1, 2.0);
        let harness = Harness::new();
        harness.call(|reply| Command::Play {
            file_id: "clip".into(), path, duration_ms: 2000, position_ms: 250,
            end_ms: Some(675), reply: Some(reply),
        }).unwrap();
        let plan = harness.backend.last();
        assert_eq!((plan.start_sample, plan.end_sample), (4000, 10800));
        plan.control.cursor.store(6800, Ordering::Relaxed);
        assert_eq!(harness.wait_for(|event| event.state == "ended").position_ms, 675);
    }

    #[test]
    fn reaching_the_end_emits_ended_at_the_duration() {
        let (_dir, path) = write_wav("e.wav", 16_000, 1, 1.0);
        let harness = Harness::new();
        harness.play("file-a", &path, 1000, 0).unwrap();
        let plan = harness.backend.last();
        let remaining = (plan.samples.len() - plan.start_sample) as u64;
        plan.control.cursor.store(remaining, Ordering::Relaxed);
        let ended = harness.wait_for(|event| event.state == "ended");
        assert_eq!(ended.file_id, "file-a");
        assert_eq!(ended.position_ms, 1000);
    }

    #[test]
    fn position_request_is_clamped_to_duration() {
        let (_dir, path) = write_wav("f.wav", 16_000, 1, 1.0);
        let harness = Harness::new();
        harness.play("file-a", &path, 1000, 9000).unwrap();
        let started = harness.wait_for(|event| event.state == "playing");
        assert_eq!(started.position_ms, 1000);
        let ended = harness.wait_for(|event| event.state == "ended");
        assert_eq!(ended.position_ms, 1000);
    }

    #[test]
    fn disconnected_device_does_not_report_end_of_recording() {
        let (_dir, path) = write_wav("g.wav", 16_000, 1, 1.0);
        let harness = Harness::new();
        harness.play("file-a", &path, 1000, 300).unwrap();
        harness.backend.last().control.failed.store(true, Ordering::Relaxed);
        let failure = harness.wait_for(|event| event.state == "error");
        assert_eq!(failure.position_ms, 300);
        assert!(failure.error.unwrap().contains("устройств"));
        assert!(!harness.snapshot().iter().any(|event| event.state == "ended"));
    }

    #[test]
    fn forget_drops_cached_pcm_and_stops_playback() {
        let (_dir, path) = write_wav("h.wav", 16_000, 1, 1.0);
        let harness = Harness::new();
        harness.play("file-a", &path, 1000, 0).unwrap();
        harness.wait_for(|event| event.state == "playing");
        assert_eq!(harness.cache.lock().unwrap().len(), 1);
        harness.call(|reply| Command::Forget { file_id: "file-b".into(), reply: Some(reply) }).unwrap();
        assert_eq!(harness.cache.lock().unwrap().len(), 1);
        harness.call(|reply| Command::Forget { file_id: "file-a".into(), reply: Some(reply) }).unwrap();
        harness.wait_for(|event| event.state == "stopped");
        assert!(harness.cache.lock().unwrap().is_empty());
    }

    #[test]
    fn decode_failure_reports_error_event_and_reply() {
        let dir = tempfile::tempdir().unwrap();
        let missing = dir.path().join("missing.wav");
        let harness = Harness::new();
        let error = harness.play("file-a", &missing, 1000, 0).unwrap_err();
        assert_eq!(error, MISSING_SOURCE);
        let failed = harness.wait_for(|event| event.state == "error");
        assert_eq!(failed.file_id, "file-a");
        assert_eq!(failed.error.as_deref(), Some(MISSING_SOURCE));
        assert_eq!(harness.backend.count(), 0);
    }

    #[test]
    fn replacing_cached_path_uses_the_new_file() {
        let (_dir_a, path_a) = write_wav("a.wav", 16_000, 1, 0.5);
        let (_dir_b, path_b) = write_wav("b.wav", 16_000, 1, 1.0);
        let harness = Harness::new();
        harness.play("file-a", &path_a, 500, 0).unwrap();
        harness.wait_for(|event| event.state == "playing");
        harness.play("file-a", &path_b, 1000, 0).unwrap();
        let source = harness.cache.lock().unwrap().get("file-a").cloned().unwrap();
        assert_eq!(source.path, path_b);
        assert_eq!(source.decoded().unwrap().duration_ms, 1000);
    }

    #[test]
    fn events_for_unknown_file_are_never_emitted() {
        let (_dir, path) = write_wav("i.wav", 16_000, 1, 0.5);
        let harness = Harness::new();
        harness.play("file-a", &path, 500, 0).unwrap();
        harness.wait_for(|event| event.state == "playing");
        let positions: Vec<_> = harness.snapshot().into_iter().filter(|event| event.state == "playing").collect();
        assert!(positions.iter().all(|event| event.file_id == "file-a"));
    }
}
