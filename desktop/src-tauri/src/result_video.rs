//! Local Result video is a revocable lease on a verified transcript source.
//! No path, output directory or FFmpeg option is accepted from the webview.

use std::io::{Read, Seek};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::AtomicBool;
use std::sync::Arc;
use std::time::Duration;
use tauri::{AppHandle, State};
use tauri_plugin_dialog::DialogExt;
use tokio::process::Command;
use tokio::sync::{oneshot, Mutex};

use crate::bundled_ffmpeg;
use crate::media_import::MediaImportState;
use crate::video_stream::{Current, Lease, Stream};

const UNAVAILABLE: &str = "video_unavailable";
const SOURCE: &str = "source_unavailable";
const STALE: &str = "video_closed";
const EXPORT: &str = "export_failed";
const EXISTS: &str = "clip_exists";
const INVALID: &str = "invalid_clip";

pub(crate) struct VideoState {
    stream: Option<Stream>,
    export: Mutex<()>,
}

impl VideoState {
    pub fn new(config: &mut tauri::Config) -> Self {
        Self { stream: Stream::bind(config).ok(), export: Mutex::new(()) }
    }

    pub fn shutdown(&self) {
        if let Some(stream) = &self.stream { stream.shutdown(); }
    }

    pub fn revoke(&self, file_id: &str, ticket: Option<u64>) {
        if let Some(stream) = &self.stream { stream.revoke(file_id, ticket); }
    }

    pub fn exporting(&self) -> bool { self.export.try_lock().is_err() }
}

// A container signature supplies the HTTP type, never the decision to show
// video. In particular M4A, audio WebM and MP3 cover art are not videos.
fn content_type(header: &[u8]) -> &'static str {
    if matches!(header.get(4..8), Some(b"ftyp" | b"moov" | b"mdat" | b"wide")) { "video/mp4" }
    else if header.starts_with(b"\x1a\x45\xdf\xa3") {
        if header.windows(4).any(|s| s == b"webm") { "video/webm" } else { "video/x-matroska" }
    } else if header.starts_with(b"RIFF") && header.get(8..12) == Some(b"AVI ") { "video/x-msvideo" }
    else if header.starts_with(b"OggS") { "video/ogg" }
    else if header.starts_with(b"\x30\x26\xb2\x75") { "video/x-ms-wmv" }
    else if header.starts_with(b"\x47") { "video/mp2t" }
    else if header.starts_with(b"\x00\x00\x01") { "video/mpeg" }
    else { "application/octet-stream" }
}

struct Media {
    path: PathBuf,
    mime: &'static str,
    duration_ms: u64,
    command: Command,
}

fn prepare(binary: (PathBuf, [u8; 32]), lease: &Lease) -> Result<Media, String> {
    let (source, mut file) = crate::transcript::verified_file(&lease.file_id).map_err(|_| SOURCE)?;
    if source != lease.source { return Err(SOURCE.into()); }
    let mut header = [0; 256];
    file.rewind().map_err(|_| SOURCE)?;
    let n = file.read(&mut header).map_err(|_| SOURCE)?;
    let path = std::path::absolute(source.path).map_err(|_| SOURCE)?;
    let verified = bundled_ffmpeg::verified_command(&binary.0, &binary.1, &AtomicBool::new(false)).map_err(|_| UNAVAILABLE)?;
    let mut command = Command::from(verified);
    command.args(["-nostdin", "-hide_banner", "-nostats", "-loglevel", "error", "-n", "-abort_on", "empty_output_stream"])
        .args(["-protocol_whitelist", "file,pipe", "-threads", "2"])
        .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).kill_on_drop(true);
    Ok(Media { path, mime: content_type(&header[..n]), duration_ms: source.duration_ms, command })
}

async fn prepare_in_background(binary: (PathBuf, [u8; 32]), lease: Arc<Lease>) -> Result<Media, String> {
    tokio::task::spawn_blocking(move || prepare(binary, &lease)).await.map_err(|_| UNAVAILABLE)?
}

async fn run(command: &mut Command, current: &mut Current, timeout: Duration) -> Result<bool, String> {
    if current.has_changed().unwrap_or(true) { return Err(STALE.into()); }
    let mut child = command.spawn().map_err(|_| UNAVAILABLE)?;
    let error = tokio::select! {
        biased;
        _ = current.changed() => STALE,
        status = child.wait() => return status.map(|value| value.success()).map_err(|_| UNAVAILABLE.into()),
        _ = tokio::time::sleep(timeout) => UNAVAILABLE,
    };
    let _ = child.kill().await;
    Err(error.into())
}

async fn has_video(mut media: Media, current: &mut Current) -> Result<bool, String> {
    // Upper-case V excludes attached pictures, thumbnails and cover art. Copy
    // only one real packet; never decode an entire file just to open Result.
    media.command.arg("-i").arg(media.path)
        .args(["-map", "0:V:0", "-c", "copy", "-frames:v", "1", "-f", "null", "pipe:1"]);
    run(&mut media.command, current, Duration::from_secs(15)).await
}

#[tauri::command]
pub(crate) async fn open_result_video(
    app: AppHandle,
    video: State<'_, VideoState>,
    media: State<'_, MediaImportState>,
    file_id: String,
    ticket: u64,
) -> Result<Option<String>, String> {
    let source = crate::transcript::source(&file_id).ok_or(SOURCE)?;
    if !media.may_preview(&source.path) { return Ok(None); }
    let binary = bundled_ffmpeg::packaged(&app).map_err(|_| UNAVAILABLE)?;
    open(&video, binary, file_id, ticket).await
}

async fn open(video: &VideoState, binary: (PathBuf, [u8; 32]), file_id: String, ticket: u64) -> Result<Option<String>, String> {
    let stream = video.stream.as_ref().ok_or(UNAVAILABLE)?;
    let (lease, mut current) = stream.begin(file_id, ticket)?;
    let result = async {
        let input = prepare_in_background(binary.clone(), lease.clone()).await?;
        let mime = input.mime;
        if !has_video(input, &mut current).await? { return Ok(None); }
        if !current.borrow().as_ref().is_some_and(|s| Arc::ptr_eq(s, &lease)) { return Err(STALE.into()); }
        lease.decoder.set(binary).map_err(|_| STALE)?;
        lease.mime.set(mime).map_err(|_| STALE)?;
        Ok(Some(stream.url(&lease)))
    }.await;
    if !matches!(result, Ok(Some(_))) { stream.revoke(&lease.file_id, Some(ticket)); }
    result
}

#[tauri::command]
pub(crate) fn release_result_video(video: State<'_, VideoState>, file_id: String, ticket: u64) {
    video.revoke(&file_id, Some(ticket));
}

fn validate_interval(start: u64, end: u64, duration: u64) -> Result<(), String> {
    if end <= start || end > duration { return Err(INVALID.into()); }
    Ok(())
}

async fn write_clip(
    mut media: Media, current: &mut Current, destination: &Path, start: u64, end: u64,
) -> Result<(), String> {
    validate_interval(start, end, media.duration_ms)?;
    if !destination.is_absolute() || destination.file_name().is_none() { return Err(EXPORT.into()); }
    if destination == media.path || destination.try_exists().map_err(|_| EXPORT)? { return Err(EXISTS.into()); }
    // FFmpeg needs a seekable output for MP4. Write only in a new private
    // directory on the destination volume; never pass the final name to -y.
    let scratch = crate::asr_long_private_temp::PrivateTempDir::new_in(destination.parent().ok_or(EXPORT)?).map_err(|_| EXPORT)?;
    let temp = tempfile::TempPath::try_from_path(scratch.path().join("clip.mp4")).map_err(|_| EXPORT)?;
    media.command.arg("-ss").arg(format!("{start}ms")).arg("-i").arg(&media.path)
        .arg("-t").arg(format!("{}ms", end - start))
        .args(["-map", "0:V:0", "-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1", "-sn", "-dn"])
        .args(["-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2", "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3", "-threads:v", "2"])
        .args(["-c:a", "aac", "-ac", "2", "-b:a", "160k", "-movflags", "+faststart", "-f", "mp4"]).arg(&temp);
    let timeout = Duration::from_secs(60 + (end - start) / 100);
    if !run(&mut media.command, current, timeout).await? { return Err(EXPORT.into()); }
    if current.has_changed().unwrap_or(true) { return Err(STALE.into()); }
    temp.persist_noclobber(destination).map_err(|err| if err.error.kind() == std::io::ErrorKind::AlreadyExists { EXISTS } else { EXPORT })?;
    Ok(())
}

#[tauri::command]
pub(crate) async fn export_video_clip(
    app: AppHandle,
    video: State<'_, VideoState>,
    file_id: String,
    ticket: u64,
    start_ms: u64,
    end_ms: u64,
) -> Result<Option<String>, String> {
    let _guard = video.export.try_lock().map_err(|_| "export_busy")?;
    crate::updater::ensure_running(&app).map_err(|_| "export_busy")?;
    let mut current = video.stream.as_ref().ok_or(UNAVAILABLE)?.current();
    let lease = current.borrow().clone().filter(|s| s.file_id == file_id && s.ticket == ticket && s.mime.get().is_some()).ok_or(STALE)?;
    let source = &lease.source;
    validate_interval(start_ms, end_ms, source.duration_ms)?;
    let stem = source.path.file_stem().and_then(|s| s.to_str()).unwrap_or("video");
    let (sender, receiver) = oneshot::channel();
    app.dialog().file().set_file_name(format!("{stem}-clip.mp4")).add_filter("MP4", &["mp4"])
        .save_file(move |path| { let _ = sender.send(path); });
    let Some(selected) = receiver.await.map_err(|_| EXPORT)? else { return Ok(None) };
    let path = selected.into_path().map_err(|_| EXPORT)?.with_extension("mp4");
    if current.has_changed().unwrap_or(true) { return Err(STALE.into()); }
    let binary = lease.decoder.get().ok_or(UNAVAILABLE)?.clone();
    let media = prepare_in_background(binary, lease).await?;
    write_clip(media, &mut current, &path, start_ms, end_ms).await?;
    Ok(path.file_name().map(|name| name.to_string_lossy().into_owned()))
}

#[cfg(test)]
mod tests;
