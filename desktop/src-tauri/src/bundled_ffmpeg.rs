//! The installed executable is never its own trust anchor. Both transcription
//! and Result media operations use the manifest embedded by build.rs.

use ring::digest::{Context, SHA256};
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use tauri::{AppHandle, Manager};

const MANIFEST: &str = include_str!(concat!(env!("OUT_DIR"), "/gigaam_ffmpeg_sha256sums"));

fn manifest_digest(manifest: &str, executable: &str) -> Result<[u8; 32], String> {
    let mut lines = manifest.lines();
    let line = lines.next().ok_or_else(|| "Не упакован проверенный FFmpeg".to_string())?;
    if lines.next().is_some() {
        return Err("Некорректный встроенный манифест FFmpeg".into());
    }
    let (hex, name) = line.split_once("  ").ok_or_else(|| "Некорректный встроенный манифест FFmpeg".to_string())?;
    if name != executable || hex.len() != 64 || !hex.bytes().all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)) {
        return Err("Некорректный встроенный манифест FFmpeg".into());
    }
    let mut digest = [0u8; 32];
    for (index, byte) in digest.iter_mut().enumerate() {
        *byte = u8::from_str_radix(&hex[index * 2..index * 2 + 2], 16)
            .map_err(|_| "Некорректная контрольная сумма FFmpeg".to_string())?;
    }
    Ok(digest)
}

pub(crate) fn packaged(app: &AppHandle) -> Result<(PathBuf, [u8; 32]), String> {
    let executable = if cfg!(windows) { "ffmpeg.exe" } else { "ffmpeg" };
    let digest = manifest_digest(MANIFEST, executable)?;
    let path = app.path().resource_dir().map_err(|error| format!("Не найден каталог ресурсов: {error}"))?
        .join("ffmpeg").join(executable);
    Ok((path, digest))
}

pub(crate) fn verified_command(path: &Path, expected: &[u8; 32], cancelled: &AtomicBool) -> Result<Command, String> {
    if !path.is_absolute() || !fs::symlink_metadata(path).is_ok_and(|meta| meta.file_type().is_file()) {
        return Err("FFmpeg must be an absolute regular file, not a symlink".into());
    }
    let mut file = File::open(path).map_err(|error| error.to_string())?;
    let mut hash = Context::new(&SHA256);
    let mut bytes = [0u8; 64 * 1024];
    loop {
        if cancelled.load(Ordering::Acquire) { return Err("Отменено".into()); }
        let count = file.read(&mut bytes).map_err(|error| error.to_string())?;
        if count == 0 { break; }
        hash.update(&bytes[..count]);
    }
    if hash.finish().as_ref() != expected { return Err("FFmpeg SHA-256 mismatch".into()); }
    let mut command = Command::new(path);
    command.current_dir(path.parent().expect("absolute executable path"))
        .env_remove("LD_PRELOAD").env_remove("LD_LIBRARY_PATH")
        .env_remove("DYLD_INSERT_LIBRARIES").env_remove("DYLD_LIBRARY_PATH")
        .env_remove("FFREPORT");
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    Ok(command)
}

#[cfg(test)]
pub(crate) fn test_binary() -> (PathBuf, [u8; 32]) {
    // Opt-in tests only. Never accept a runtime digest in the application.
    let path = PathBuf::from(std::env::var_os("GIGAAM_TEST_FFMPEG").expect("set GIGAAM_TEST_FFMPEG"));
    assert!(path.is_absolute());
    let mut hash = Context::new(&SHA256);
    let mut file = File::open(&path).unwrap();
    let mut block = [0; 65536];
    loop {
        let count = file.read(&mut block).unwrap();
        if count == 0 { break; }
        hash.update(&block[..count]);
    }
    (path, hash.finish().as_ref().try_into().unwrap())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn manifest_requires_exactly_the_packaged_binary() {
        let hash = "a".repeat(64);
        assert_eq!(manifest_digest(&format!("{hash}  ffmpeg\n"), "ffmpeg").unwrap(), [0xaa; 32]);
        assert!(manifest_digest("", "ffmpeg").is_err());
        assert!(manifest_digest(&format!("{hash}  ffmpeg.exe\n"), "ffmpeg").is_err());
        assert!(manifest_digest(&format!("{hash}  ffmpeg\n{hash}  ffmpeg\n"), "ffmpeg").is_err());
    }

    #[test]
    fn refuses_changed_binary_before_launch() {
        let file = tempfile::NamedTempFile::new().unwrap();
        assert!(verified_command(file.path(), &[0; 32], &AtomicBool::new(false)).is_err());
    }
}
