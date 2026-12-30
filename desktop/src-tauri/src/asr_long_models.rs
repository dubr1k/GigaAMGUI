//! Provision the tract-compatible powerset model in the application's model cache.
//!
//! The cache directory must be controlled by the application user. Downloads are
//! never exposed under the model name until their exact size and SHA-256 match the
//! pinned upstream artifact. Independent processes may download concurrently;
//! each owns its temporary file and can publish only the same verified bytes.
//! Errors and cancellation explicitly remove the partial file; dropping a
//! pending future attempts the same cleanup. An unclean process termination or
//! a filesystem cleanup failure can leave an orphaned temporary file.

use std::fmt;
use std::fs::{self, File};
use std::future::Future;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use reqwest::{header, redirect::Policy, Client, StatusCode};
use sha2::{Digest, Sha256};
use tempfile::NamedTempFile;

use crate::asr::ModelProgress;

const MODEL_NAME: &str = "powerset_fp32_tract.onnx";
const TEMP_PREFIX: &str = ".segmentation-";
const CANCEL_INTERVAL: Duration = Duration::from_millis(100);
const READ_TIMEOUT: Duration = Duration::from_secs(30);

// Polyvoice 1.0.0's models.powerset_fp32_tract manifest entry:
// https://raw.githubusercontent.com/ekhodzitsky/polyvoice/v1.0.0/src/models/manifest.toml
const OFFICIAL_MODEL: ModelSpec<'static> = ModelSpec {
    url: "https://github.com/ekhodzitsky/polyvoice/releases/download/models-tract-v1/powerset_fp32_tract.onnx",
    size: 5_985_883,
    sha256: [
        0xd5, 0x33, 0x5d, 0xe3, 0x34, 0xa2, 0x44, 0x70, 0xb1, 0xf0, 0x32, 0x6f, 0x72, 0xe5,
        0x13, 0xc5, 0x9e, 0x15, 0x63, 0x08, 0xa7, 0x8b, 0xa3, 0xe1, 0x62, 0x68, 0x51, 0xf5,
        0x70, 0x69, 0x6c, 0xe4,
    ],
    #[cfg(test)]
    partial_written: None,
};

#[derive(Clone, Copy)]
struct ModelSpec<'a> {
    url: &'a str,
    size: u64,
    sha256: [u8; 32],
    // Signal only after bytes reach the open file, without relying on directory metadata.
    #[cfg(test)]
    partial_written: Option<&'a tokio::sync::Notify>,
}

#[derive(Debug)]
enum InstallError {
    Cancelled,
    Cleanup(String),
    Failed(String),
}

impl fmt::Display for InstallError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Cancelled => write!(f, "Задание отменено"),
            Self::Cleanup(message) | Self::Failed(message) => f.write_str(message),
        }
    }
}

fn check_cancelled(cancelled: &AtomicBool) -> Result<(), InstallError> {
    if cancelled.load(Ordering::Relaxed) {
        Err(InstallError::Cancelled)
    } else {
        Ok(())
    }
}

// gigastt-core 2.22.0 downloads this exact file. The embedder independently
// checks the same digest when opening it for inference.
const SPEAKER: ModelSpec<'static> = ModelSpec {
    url: "https://huggingface.co/onnx-community/wespeaker-voxceleb-resnet34-LM/resolve/main/onnx/model.onnx",
    size: 26_535_549,
    sha256: super::embedder::MODEL_SHA256,
    #[cfg(test)]
    partial_written: None,
};

fn directory(path: &Path) -> bool {
    let Ok(meta) = path.symlink_metadata() else { return false };
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        if meta.file_attributes() & 0x400 != 0 { return false; } // reparse point
    }
    meta.is_dir()
}

// A legacy file must remain intact. Never hard-link mutable cache entries.
// Verify the actual temporary file before publishing; a concurrent writer can
// win only if its copy is also valid.
fn copy_verified(source: &Path, dest: &Path, spec: ModelSpec<'_>, cancel: &AtomicBool, on_progress: &mut impl FnMut(ModelProgress)) -> Result<(), String> {
    let parent = dest.parent().filter(|dir| directory(dir)).ok_or("Недоступен каталог модели")?;
    let mut tmp = NamedTempFile::new_in(parent).map_err(|e| e.to_string())?;
    let mut input = File::open(source).map_err(|e| e.to_string())?.take(spec.size + 1);
    std::io::copy(&mut input, &mut tmp).map_err(|e| e.to_string())?;
    tmp.rewind().map_err(|e| e.to_string())?;
    if !verify_contents(&mut tmp, spec, cancel, on_progress).map_err(|e| e.to_string())? {
        return Err("Не совпадает SHA-256 копии модели диаризации".into());
    }
    tmp.as_file().sync_all().map_err(|e| e.to_string())?;
    super::super::check_cancelled(cancel)?;
    if let Err(error) = tmp.persist_noclobber(dest) {
        if !cached_model_is_valid(dest, spec, cancel, on_progress).map_err(|e| e.to_string())? {
            return Err(format!("Не удалось сохранить модель {}: {}", dest.display(), error.error));
        }
    }
    Ok(())
}

// The ASR directory may not exist (TinyASR has a separate data root).
// Search only known sibling directories, never arbitrary user paths.
fn shared_path(asr: &Path, name: &str, spec: ModelSpec<'_>, cancel: &AtomicBool, on_progress: &mut impl FnMut(ModelProgress)) -> Result<PathBuf, String> {
    super::super::check_cancelled(cancel)?;
    let root = asr.parent().ok_or("Нет каталога моделей")?;
    let shared = root.join("wespeaker");
    fs::create_dir_all(&shared).map_err(|e| e.to_string())?;
    if !directory(&shared) { return Err("Недопустимый каталог WeSpeaker".into()); }
    let dest = shared.join(name);
    if cached_model_is_valid(&dest, spec, cancel, on_progress).map_err(|e| e.to_string())? {
        return Ok(dest);
    }
    if dest.exists() {
        // A concurrent process may have just published its verified copy.
        if cached_model_is_valid(&dest, spec, cancel, on_progress).map_err(|e| e.to_string())? {
            return Ok(dest);
        }
        return Err(format!("Повреждён файл {}. Переместите его и повторите загрузку", dest.display()));
    }
    for id in super::super::MODELS.iter().map(|m| m.0)
        .chain(["v4_rnnt", "v4_ctc", "multilingual_v2_rnnt", super::super::TINYASR_ID])
    {
        super::super::check_cancelled(cancel)?;
        let old = root.join(id);
        let file = old.join(name);
        if directory(&old) && matches!(cached_model_is_valid(&file, spec, cancel, on_progress), Ok(true)) {
            copy_verified(&file, &dest, spec, cancel, on_progress)?;
            break;
        }
    }
    super::super::check_cancelled(cancel)?;
    Ok(dest)
}

pub(crate) async fn ensure_speaker_model(
    asr: &Path, cancel: &AtomicBool, mut on_progress: impl FnMut(ModelProgress),
) -> Result<(), String> {
    use gigastt_core::model::SPEAKER_MODEL_FILE;
    let path = shared_path(asr, SPEAKER_MODEL_FILE, SPEAKER, cancel, &mut on_progress)?;
    if !path.is_file() {
        // Keep the shared destination private until a no-clobber publication.
        let shared = path.parent().ok_or("Нет каталога WeSpeaker")?;
        let staging = tempfile::tempdir_in(shared).map_err(|e| e.to_string())?;
        let destination = staging.path().join(SPEAKER_MODEL_FILE);
        let client = speaker_client()?;
        download_and_install(&client, staging.path(), &destination, SPEAKER, cancel, &mut on_progress)
            .await
            .map_err(|e| format!("Не удалось загрузить WeSpeaker: {e}"))?;
        copy_verified(&destination, &path, SPEAKER, cancel, &mut on_progress)?;
    }
    // Only the short-form core engine requires an adjacent speaker file.
    if super::super::MODELS.iter().any(|m| asr.ends_with(m.0)) {
        let adjacent = asr.join(SPEAKER_MODEL_FILE);
        if !cached_model_is_valid(&adjacent, SPEAKER, cancel, &mut on_progress).map_err(|e| e.to_string())? {
            copy_verified(&path, &adjacent, SPEAKER, cancel, &mut on_progress)?;
        }
    }
    Ok(())
}

pub(crate) async fn ensure_segmentation_model(
    asr: &Path, cancelled: &AtomicBool, mut on_progress: impl FnMut(ModelProgress),
) -> Result<PathBuf, String> {
    let path = shared_path(asr, MODEL_NAME, OFFICIAL_MODEL, cancelled, &mut on_progress)?;
    if path.is_file() { return Ok(path); }
    let shared = path.parent().ok_or("Нет каталога сегментации")?;
    ensure_model(shared, cancelled, OFFICIAL_MODEL, official_client, &mut on_progress)
        .await.map_err(|error| error.to_string())
}

fn speaker_client() -> Result<Client, String> {
    let policy = Policy::custom(|attempt| {
        let url = attempt.url();
        if attempt.previous().len() < 5
            && url.scheme() == "https"
            && url.username().is_empty()
            && url.password().is_none()
            && url.port().map_or(true, |port| port == 443)
        {
            attempt.follow()
        } else {
            attempt.error("untrusted speaker model redirect")
        }
    });
    Client::builder()
        .https_only(true)
        .redirect(policy)
        .connect_timeout(Duration::from_secs(20))
        .read_timeout(READ_TIMEOUT)
        .build()
        .map_err(|_| "Не удалось создать клиент загрузки модели диаризации".into())
}

fn official_client() -> Result<Client, InstallError> {
    official_client_with_read_timeout(READ_TIMEOUT)
}

fn official_client_with_read_timeout(read_timeout: Duration) -> Result<Client, InstallError> {
    let policy = Policy::custom(|attempt| {
        let url = attempt.url();
        let allowed = attempt.previous().len() < 5
            && url.scheme() == "https"
            && url.username().is_empty()
            && url.password().is_none()
            && url.port().map_or(true, |port| port == 443)
            && matches!(url.host_str(), Some("github.com" | "release-assets.githubusercontent.com"));
        if allowed {
            attempt.follow()
        } else {
            attempt.error("untrusted model download redirect")
        }
    });
    Client::builder()
        .https_only(true)
        .redirect(policy)
        .connect_timeout(Duration::from_secs(20))
        .read_timeout(read_timeout)
        .build()
        .map_err(|_| InstallError::Failed("Не удалось создать клиент загрузки модели сегментации".into()))
}

async fn ensure_model<F>(
    model_dir: &Path,
    cancelled: &AtomicBool,
    spec: ModelSpec<'_>,
    make_client: F,
    mut on_progress: impl FnMut(ModelProgress),
) -> Result<PathBuf, InstallError>
where
    F: FnOnce() -> Result<Client, InstallError>,
{
    let destination = model_dir.join(MODEL_NAME);
    if cached_model_is_valid(&destination, spec, cancelled, &mut on_progress)? {
        return Ok(destination);
    }
    check_cancelled(cancelled)?;
    fs::create_dir_all(model_dir).map_err(|error| {
        InstallError::Failed(format!("Не удалось создать каталог модели сегментации: {error}"))
    })?;
    // Another instance may have completed installation while the directory was created.
    if cached_model_is_valid(&destination, spec, cancelled, &mut on_progress)? {
        return Ok(destination);
    }
    let client = make_client()?;
    let result = download_and_install(&client, model_dir, &destination, spec, cancelled, &mut on_progress).await;
    match result {
        Ok(()) => {
            check_cancelled(cancelled)?;
            Ok(destination)
        }
        Err(InstallError::Cancelled) => Err(InstallError::Cancelled),
        Err(error @ InstallError::Cleanup(_)) => Err(error),
        Err(error) => {
            // A concurrent process may have published a complete model even if
            // this download failed. Never treat its mere existence as success.
            match cached_model_is_valid(&destination, spec, cancelled, &mut on_progress) {
                Ok(true) => Ok(destination),
                Ok(false) => Err(error),
                Err(InstallError::Cancelled) => Err(InstallError::Cancelled),
                Err(cache_error) => Err(InstallError::Failed(format!("{error}; {cache_error}"))),
            }
        }
    }
}

fn cached_model_is_valid(
    path: &Path,
    spec: ModelSpec<'_>,
    cancelled: &AtomicBool,
    on_progress: &mut impl FnMut(ModelProgress),
) -> Result<bool, InstallError> {
    check_cancelled(cancelled)?;
    let metadata = match fs::symlink_metadata(path) {
        Ok(metadata) => metadata,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(false),
        Err(error) => {
            return Err(InstallError::Failed(format!("Не удалось проверить кэш модели сегментации: {error}")));
        }
    };
    if !metadata.file_type().is_file() {
        return Err(InstallError::Failed("Путь модели сегментации занят не обычным файлом".into()));
    }
    if metadata.len() != spec.size {
        return Ok(false);
    }
    let mut file = File::open(path).map_err(|error| {
        InstallError::Failed(format!("Не удалось открыть кэш модели сегментации: {error}"))
    })?;
    let opened = file.metadata().map_err(|error| {
        InstallError::Failed(format!("Не удалось проверить файл модели сегментации: {error}"))
    })?;
    if !opened.is_file() || opened.len() != spec.size {
        return Ok(false);
    }
    verify_contents(&mut file, spec, cancelled, on_progress)
}

fn verify_contents(
    reader: &mut impl Read,
    spec: ModelSpec<'_>,
    cancelled: &AtomicBool,
    on_progress: &mut impl FnMut(ModelProgress),
) -> Result<bool, InstallError> {
    let mut hasher = Sha256::new();
    let mut buffer = [0u8; 64 * 1024];
    let mut size = 0u64;
    loop {
        check_cancelled(cancelled)?;
        let count = reader.read(&mut buffer).map_err(|error| {
            InstallError::Failed(format!("Не удалось прочитать модель сегментации: {error}"))
        })?;
        if count == 0 {
            break;
        }
        size = size.saturating_add(count as u64);
        if size > spec.size {
            return Ok(false);
        }
        hasher.update(&buffer[..count]);
        on_progress(ModelProgress::Verify { bytes_done: size.min(spec.size), bytes_total: spec.size });
    }
    check_cancelled(cancelled)?;
    Ok(size == spec.size && hasher.finalize()[..] == spec.sha256[..])
}

// Dropping this future also drops the request and any owned temporary file.
async fn cancellable<F: Future>(future: F, cancelled: &AtomicBool) -> Result<F::Output, InstallError> {
    tokio::pin!(future);
    loop {
        check_cancelled(cancelled)?;
        tokio::select! {
            output = &mut future => {
                check_cancelled(cancelled)?;
                return Ok(output);
            }
            _ = tokio::time::sleep(CANCEL_INTERVAL) => {}
        }
    }
}

async fn download_and_install(
    client: &Client,
    model_dir: &Path,
    destination: &Path,
    spec: ModelSpec<'_>,
    cancelled: &AtomicBool,
    on_progress: &mut impl FnMut(ModelProgress),
) -> Result<(), InstallError> {
    let request = client.get(spec.url).header(header::ACCEPT_ENCODING, "identity").send();
    let mut response = cancellable(request, cancelled).await?
        .map_err(|_| InstallError::Failed("Не удалось загрузить модель сегментации".into()))?;
    if response.status() != StatusCode::OK {
        return Err(InstallError::Failed(format!(
            "Сервер модели сегментации вернул HTTP {}", response.status().as_u16()
        )));
    }
    if response.content_length().is_some_and(|length| length != spec.size) {
        return Err(InstallError::Failed("Неверный размер ответа модели сегментации".into()));
    }
    check_cancelled(cancelled)?;
    on_progress(ModelProgress::Download { bytes_done: 0, bytes_total: spec.size });
    let mut temporary = tempfile::Builder::new()
        .prefix(TEMP_PREFIX)
        .suffix(".part")
        .rand_bytes(16)
        .tempfile_in(model_dir)
        .map_err(|error| InstallError::Failed(format!("Не удалось создать временный файл модели: {error}")))?;
    if let Err(error) = receive_and_verify(&mut response, &mut temporary, spec, cancelled, on_progress).await {
        return Err(close_failed_download(temporary, error));
    }
    if let Err(error) = check_cancelled(cancelled) {
        return Err(close_failed_download(temporary, error));
    }
    match temporary.persist(destination) {
        Ok(_) => Ok(()),
        Err(error) => {
            let reason = InstallError::Failed(format!("Не удалось сохранить модель сегментации: {}", error.error));
            Err(close_failed_download(error.file, reason))
        }
    }
}

async fn receive_and_verify(
    response: &mut reqwest::Response,
    temporary: &mut NamedTempFile,
    spec: ModelSpec<'_>,
    cancelled: &AtomicBool,
    on_progress: &mut impl FnMut(ModelProgress),
) -> Result<(), InstallError> {
    let mut size = 0u64;
    loop {
        let chunk = cancellable(response.chunk(), cancelled).await?
            .map_err(|_| InstallError::Failed("Не удалось прочитать загрузку модели сегментации".into()))?;
        let Some(chunk) = chunk else { break };
        if (chunk.len() as u64) > spec.size.saturating_sub(size) {
            return Err(InstallError::Failed("Загрузка модели сегментации превышает ожидаемый размер".into()));
        }
        for block in chunk.chunks(64 * 1024) {
            check_cancelled(cancelled)?;
            temporary.write_all(block).map_err(|error| {
                InstallError::Failed(format!("Не удалось записать модель сегментации: {error}"))
            })?;
            size += block.len() as u64;
            on_progress(ModelProgress::Download { bytes_done: size.min(spec.size), bytes_total: spec.size });
            #[cfg(test)]
            if let Some(partial_written) = spec.partial_written {
                partial_written.notify_one();
            }
        }
    }
    if size != spec.size {
        return Err(InstallError::Failed("Загрузка модели сегментации неполная".into()));
    }
    temporary.flush().and_then(|_| temporary.seek(SeekFrom::Start(0))).map_err(|error| {
        InstallError::Failed(format!("Не удалось проверить загруженную модель сегментации: {error}"))
    })?;
    if !verify_contents(temporary, spec, cancelled, on_progress)? {
        return Err(InstallError::Failed("SHA-256 загруженной модели сегментации не совпадает".into()));
    }
    check_cancelled(cancelled)?;
    temporary.as_file().sync_all().map_err(|error| {
        InstallError::Failed(format!("Не удалось синхронизировать модель сегментации: {error}"))
    })?;
    Ok(())
}

fn close_failed_download(temporary: NamedTempFile, error: InstallError) -> InstallError {
    match temporary.close() {
        Ok(()) => error,
        Err(cleanup) => InstallError::Cleanup(format!("{error}; не удалось удалить временный файл модели: {cleanup}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::{TcpListener, TcpStream};
    use std::sync::mpsc;
    use std::thread::{self, JoinHandle};
    use std::time::Instant;

    const FIXTURE: &[u8] = b"abc";
    // SHA-256 of the fixture, kept independently of the code under test.
    const FIXTURE_SHA256: [u8; 32] = [
        0xba, 0x78, 0x16, 0xbf, 0x8f, 0x01, 0xcf, 0xea, 0x41, 0x41, 0x40, 0xde, 0x5d, 0xae,
        0x22, 0x23, 0xb0, 0x03, 0x61, 0xa3, 0x96, 0x17, 0x7a, 0x9c, 0xb4, 0x10, 0xff, 0x61,
        0xf2, 0x00, 0x15, 0xad,
    ];

    fn fixture_spec(url: &str) -> ModelSpec<'_> {
        ModelSpec {
            url,
            size: FIXTURE.len() as u64,
            sha256: FIXTURE_SHA256,
            partial_written: None,
        }
    }

    fn test_client() -> Result<Client, InstallError> {
        Client::builder().no_proxy().timeout(Duration::from_secs(5)).build()
            .map_err(|error| InstallError::Failed(error.to_string()))
    }

    fn response(body: &[u8], length: usize) -> Vec<u8> {
        let mut bytes = format!("HTTP/1.1 200 OK\r\nContent-Length: {length}\r\nConnection: close\r\n\r\n").into_bytes();
        bytes.extend_from_slice(body);
        bytes
    }

    // Accept every connection before responding, so the concurrency case really
    // has two downloads in flight rather than the second one finding the cache.
    fn server(replies: Vec<Vec<u8>>) -> (String, JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let url = format!("http://{}/model", listener.local_addr().unwrap());
        let thread = thread::spawn(move || {
            let mut streams: Vec<TcpStream> = Vec::new();
            let deadline = Instant::now() + Duration::from_secs(3);
            while streams.len() < replies.len() {
                match listener.accept() {
                    Ok((stream, _)) => {
                        stream.set_nonblocking(false).unwrap();
                        stream.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
                        streams.push(stream);
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::WouldBlock && Instant::now() < deadline => {
                        thread::sleep(Duration::from_millis(5));
                    }
                    Err(error) => panic!("server did not accept all requests: {error}"),
                }
            }
            for (mut stream, reply) in streams.into_iter().zip(replies) {
                let mut request = [0u8; 4096];
                stream.read(&mut request).unwrap();
                stream.write_all(&reply).unwrap();
            }
        });
        (url, thread)
    }

    fn stalled_server() -> (String, mpsc::Sender<()>, JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/model", listener.local_addr().unwrap());
        let (release, wait_for_release) = mpsc::channel();
        let worker = thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            stream.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
            let mut request = [0u8; 4096];
            stream.read(&mut request).unwrap();
            stream.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\na").unwrap();
            wait_for_release.recv().expect("test did not release stalled response");
            drop(stream);
        });
        (url, release, worker)
    }

    fn assert_only_model(dir: &Path) {
        let entries: Vec<_> = fs::read_dir(dir).unwrap().map(|entry| entry.unwrap().file_name()).collect();
        assert_eq!(entries, vec![std::ffi::OsString::from(MODEL_NAME)]);
    }

    fn assert_partial_file(dir: &Path) {
        let mut entries = fs::read_dir(dir).unwrap();
        let entry = entries.next().expect("partial file was not created").unwrap();
        assert!(entry.file_name().to_string_lossy().starts_with(TEMP_PREFIX));
        // Read through a file handle: Windows may keep directory-entry sizes stale
        // until the writer closes its handle.
        assert_eq!(fs::read(entry.path()).unwrap(), b"a");
        assert!(entries.next().is_none(), "unexpected extra file");
    }

    #[test]
    fn reuse_checks_bytes_and_preserves_legacy_files() {
        let root = tempfile::tempdir().unwrap();
        let cancel = AtomicBool::new(false);
        let spec = fixture_spec("unused");
        let old = root.path().join("v4_rnnt");
        let selected = root.path().join("multilingual_v2_rnnt");
        fs::create_dir(&old).unwrap();
        fs::write(old.join(MODEL_NAME), b"bad").unwrap();
        let shared = shared_path(&selected, MODEL_NAME, spec, &cancel, &mut |_| {}).unwrap();
        assert!(!shared.exists());
        fs::write(old.join(MODEL_NAME), FIXTURE).unwrap();
        assert_eq!(shared_path(&selected, MODEL_NAME, spec, &cancel, &mut |_| {}).unwrap(), shared);
        assert_eq!(fs::read(&shared).unwrap(), FIXTURE);
        // An older copy must never replace a user file that appeared mid-copy.
        let occupied = selected.with_file_name("occupied");
        fs::write(&occupied, b"user data").unwrap();
        assert!(copy_verified(&shared, &occupied, spec, &cancel, &mut |_| {}).is_err());
        assert_eq!(fs::read(&occupied).unwrap(), b"user data");
        assert_eq!(fs::read(old.join(MODEL_NAME)).unwrap(), FIXTURE);
        fs::remove_dir_all(&old).unwrap();
        assert_eq!(shared_path(&old, MODEL_NAME, spec, &cancel, &mut |_| {}).unwrap(), shared);
        assert!(shared_path(&old, MODEL_NAME, spec, &AtomicBool::new(true), &mut |_| {}).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn shared_cache_never_writes_through_directory_symlinks() {
        let root = tempfile::tempdir().unwrap();
        let outside = tempfile::tempdir().unwrap();
        std::os::unix::fs::symlink(outside.path(), root.path().join("wespeaker")).unwrap();
        let selected = root.path().join("v4_rnnt");
        assert!(shared_path(&selected, MODEL_NAME, fixture_spec("unused"), &AtomicBool::new(false), &mut |_| {}).is_err());
        assert!(fs::read_dir(outside.path()).unwrap().next().is_none());
    }

    #[tokio::test]
    #[ignore = "requires pinned WESPEAKER_MODEL and POWERSET_MODEL; run offline"]
    async fn switching_recognizers_reuses_both_legacy_models_offline() {
        let root = tempfile::tempdir().unwrap();
        let first = root.path().join("v4_rnnt");
        let second = root.path().join("multilingual_v2_rnnt");
        let shared = root.path().join("wespeaker");
        let speaker = gigastt_core::model::SPEAKER_MODEL_FILE;
        let cancel = AtomicBool::new(false);
        fs::create_dir(&first).unwrap();
        fs::copy(std::env::var_os("POWERSET_MODEL").unwrap(), first.join(MODEL_NAME)).unwrap();
        fs::copy(std::env::var_os("WESPEAKER_MODEL").unwrap(), first.join(speaker)).unwrap();
        let mut offline = |progress| assert!(matches!(progress, ModelProgress::Verify { .. }),
            "a model switch must not start a download");
        for dir in [&second, &first] {
            assert_eq!(ensure_segmentation_model(dir, &cancel, &mut offline).await.unwrap(), shared.join(MODEL_NAME));
            ensure_speaker_model(dir, &cancel, &mut offline).await.unwrap();
            assert_eq!(fs::read(shared.join(speaker)).unwrap(), fs::read(first.join(speaker)).unwrap());
        }
        assert!(first.join(MODEL_NAME).is_file() && first.join(speaker).is_file());
        assert!(!second.join(MODEL_NAME).exists() && !second.join(speaker).exists());
        fs::remove_dir_all(&first).unwrap();
        let core = root.path().join("v3_e2e_rnnt");
        fs::create_dir(&core).unwrap();
        ensure_speaker_model(&core, &cancel, offline).await.unwrap();
        assert_eq!(fs::read(core.join(speaker)).unwrap(), fs::read(shared.join(speaker)).unwrap());
    }

    #[tokio::test]
    async fn verified_cache_is_usable_offline_without_constructing_a_client() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join(MODEL_NAME);
        fs::write(&path, FIXTURE).unwrap();
        let cancelled = AtomicBool::new(false);
        let result = ensure_model(dir.path(), &cancelled, fixture_spec("http://127.0.0.1:1/model"), || {
            panic!("a verified cache must not construct a client")
        }, |_| {}).await.unwrap();
        assert_eq!(result, path);
        assert_eq!(fs::read(result).unwrap(), FIXTURE);
        assert_only_model(dir.path());
    }

    #[tokio::test]
    async fn stalled_read_is_bounded_by_timeout() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let (release, wait) = mpsc::channel();
        let worker = thread::spawn(move || {
            let (stream, _) = listener.accept().unwrap();
            let _ = wait.recv_timeout(Duration::from_secs(5));
            drop(stream);
        });
        let client = official_client_with_read_timeout(Duration::from_millis(100)).unwrap();
        let result = tokio::time::timeout(Duration::from_secs(3), client.get(format!("https://{address}/model")).send())
            .await
            .expect("read timeout did not fire");
        assert!(result.is_err());
        release.send(()).unwrap();
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn progress_reports_download_and_verified_bytes() {
        let dir = tempfile::tempdir().unwrap();
        let (url, worker) = server(vec![response(FIXTURE, FIXTURE.len())]);
        let mut events = Vec::new();
        ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec(&url), test_client, |progress| events.push(progress)).await.unwrap();
        worker.join().unwrap();
        let size = FIXTURE.len() as u64;
        assert_eq!(events.first(), Some(&ModelProgress::Download { bytes_done: 0, bytes_total: size }));
        assert!(events.contains(&ModelProgress::Download { bytes_done: size, bytes_total: size }));
        assert_eq!(events.last(), Some(&ModelProgress::Verify { bytes_done: size, bytes_total: size }));
    }

    #[tokio::test]
    async fn downloads_verifies_and_atomically_installs() {
        let dir = tempfile::tempdir().unwrap();
        let (url, worker) = server(vec![response(FIXTURE, FIXTURE.len())]);
        let path = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec(&url), test_client, |_| {}).await.unwrap();
        worker.join().unwrap();
        assert_eq!(path, dir.path().join(MODEL_NAME));
        assert_eq!(fs::read(path).unwrap(), FIXTURE);
        assert_only_model(dir.path());
    }

    #[tokio::test]
    async fn corrupt_cached_file_is_not_accepted_offline_or_destroyed() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join(MODEL_NAME);
        fs::write(&path, b"bad").unwrap();
        let result = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec("http://127.0.0.1:1/model"), test_client, |_| {}).await;
        assert!(result.is_err());
        assert_eq!(fs::read(path).unwrap(), b"bad");
        assert_only_model(dir.path());
    }
    #[tokio::test]
    async fn corrupt_cached_file_is_replaced_only_by_a_verified_download() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join(MODEL_NAME);
        fs::write(&path, b"bad").unwrap();
        let (url, worker) = server(vec![response(FIXTURE, FIXTURE.len())]);
        let installed = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec(&url), test_client, |_| {}).await.unwrap();
        worker.join().unwrap();
        assert_eq!(installed, path);
        assert_eq!(fs::read(path).unwrap(), FIXTURE);
        assert_only_model(dir.path());
    }


    #[tokio::test]
    async fn corrupt_download_is_rejected_and_partial_file_is_removed() {
        let dir = tempfile::tempdir().unwrap();
        let (url, worker) = server(vec![response(b"bad", FIXTURE.len())]);
        let result = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec(&url), test_client, |_| {}).await;
        worker.join().unwrap();
        assert!(result.unwrap_err().to_string().contains("SHA-256"));
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 0);
    }

    #[tokio::test]
    async fn interrupted_download_preserves_existing_cache_and_removes_partial_file() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join(MODEL_NAME);
        fs::write(&path, b"bad").unwrap();
        let (url, worker) = server(vec![response(b"a", FIXTURE.len())]);
        let result = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec(&url), test_client, |_| {}).await;
        worker.join().unwrap();
        assert!(result.is_err());
        assert_eq!(fs::read(path).unwrap(), b"bad");
        assert_only_model(dir.path());
    }

    #[tokio::test]
    async fn body_larger_than_pinned_size_is_rejected_without_a_partial_file() {
        let dir = tempfile::tempdir().unwrap();
        let reply = b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n4\r\nabcd\r\n0\r\n\r\n".to_vec();
        let (url, worker) = server(vec![reply]);
        let result = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec(&url), test_client, |_| {}).await;
        worker.join().unwrap();
        assert!(result.is_err());
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 0);
    }

    #[tokio::test]
    async fn simultaneous_installers_leave_one_complete_verified_cache_file() {
        let dir = tempfile::tempdir().unwrap();
        let (url, worker) = server(vec![response(FIXTURE, FIXTURE.len()), response(FIXTURE, FIXTURE.len())]);
        let cancelled = AtomicBool::new(false);
        let first = ensure_model(dir.path(), &cancelled, fixture_spec(&url), test_client, |_| {});
        let second = ensure_model(dir.path(), &cancelled, fixture_spec(&url), test_client, |_| {});
        let (first, second) = tokio::join!(first, second);
        worker.join().unwrap();
        assert_eq!(first.unwrap(), second.unwrap());
        assert_eq!(fs::read(dir.path().join(MODEL_NAME)).unwrap(), FIXTURE);
        assert_only_model(dir.path());
    }

    #[tokio::test]
    async fn cancellation_during_a_stalled_download_removes_its_partial_file() {
        let dir = tempfile::tempdir().unwrap();
        let (url, release, worker) = stalled_server();
        let cancelled = AtomicBool::new(false);
        let partial_written = tokio::sync::Notify::new();
        let spec = ModelSpec { partial_written: Some(&partial_written), ..fixture_spec(&url) };
        let mut install = Box::pin(ensure_model(dir.path(), &cancelled, spec, test_client, |_| {}));
        tokio::time::timeout(Duration::from_secs(4), async {
            tokio::select! {
                biased;
                result = &mut install => panic!("download ended before cancellation: {result:?}"),
                _ = partial_written.notified() => {}
            }
        }).await.expect("partial download did not start");
        assert_partial_file(dir.path());
        cancelled.store(true, Ordering::Relaxed);
        let result = tokio::time::timeout(Duration::from_secs(3), &mut install)
            .await.expect("installer did not respond to cancellation");
        assert!(matches!(&result, Err(InstallError::Cancelled)), "unexpected installer result: {result:?}");
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 0);
        release.send(()).unwrap();
        worker.join().unwrap();
    }
    #[tokio::test]
    async fn dropping_a_pending_installer_removes_its_partial_file() {
        let dir = tempfile::tempdir().unwrap();
        let (url, release, worker) = stalled_server();
        let cancelled = AtomicBool::new(false);
        let partial_written = tokio::sync::Notify::new();
        let spec = ModelSpec { partial_written: Some(&partial_written), ..fixture_spec(&url) };
        let mut install = Box::pin(ensure_model(dir.path(), &cancelled, spec, test_client, |_| {}));
        tokio::time::timeout(Duration::from_secs(4), async {
            tokio::select! {
                biased;
                result = &mut install => panic!("download completed before it could be dropped: {result:?}"),
                _ = partial_written.notified() => {}
            }
        }).await.expect("partial download did not start");
        assert_partial_file(dir.path());
        drop(install);
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 0);
        release.send(()).unwrap();
        worker.join().unwrap();
    }


    #[tokio::test]
    async fn already_cancelled_does_not_use_cache_or_network() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join(MODEL_NAME), FIXTURE).unwrap();
        let cancelled = AtomicBool::new(true);
        let result = ensure_model(dir.path(), &cancelled, fixture_spec("http://127.0.0.1:1/model"), || {
            panic!("cancelled work must not construct a client")
        }, |_| {}).await;
        assert!(matches!(result, Err(InstallError::Cancelled)));
        assert_only_model(dir.path());
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn cache_symlink_is_not_followed() {
        let dir = tempfile::tempdir().unwrap();
        let target = tempfile::NamedTempFile::new().unwrap();
        fs::write(target.path(), FIXTURE).unwrap();
        std::os::unix::fs::symlink(target.path(), dir.path().join(MODEL_NAME)).unwrap();
        let result = ensure_model(dir.path(), &AtomicBool::new(false), fixture_spec("http://127.0.0.1:1/model"), || {
            panic!("a symlink must not be accepted or downloaded over")
        }, |_| {}).await;
        assert!(result.is_err());
        assert_eq!(fs::read(target.path()).unwrap(), FIXTURE);
    }
}
