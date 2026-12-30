//! Один общий с Python профиль весов; URL и контрольные суммы зафиксированы.
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::time::Duration;

use flate2::read::GzDecoder;
use sha2::{Digest, Sha256};

use crate::asr::ModelProgress;
use crate::asr_tinyasr_language::Language;

include!("tiny_packs.rs");

fn assets(language: Language) -> [&'static Asset; 3] {
    let weights = PACKS.iter().find(|pack| pack.name == language.file()).expect("validated language");
    [weights, &ASSETS[1], &ASSETS[2]]
}

pub(crate) const REVISION: &str = "8ca4715e57fce38e7e48a3fc2558776dd29b1d53";
const LID_REVISION: &str = "3aa39d3ffd3fd25c15be35de1fbc8c2646fef238";

struct Asset {
    name: &'static str,
    repository: &'static str,
    revision: &'static str,
    prefix: &'static str,
    gzip_size: usize,
    gzip_hash: &'static str,
    size: usize,
    hash: &'static str,
}

const ASSETS: [Asset; 3] = [
    Asset {
        name: "en-ru-uk.tzf",
        repository: "tinyasr",
        revision: REVISION,
        prefix: "models/",
        gzip_size: 33400935,
        gzip_hash: "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
        size: 38257705,
        hash: "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69",
    },
    Asset {
        name: "silero_vad.onnx",
        repository: "tinyasr",
        revision: REVISION,
        prefix: "models/",
        gzip_size: 1936861,
        gzip_hash: "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
        size: 2204103,
        hash: "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
    },
    Asset {
        name: "tinylid.bin",
        repository: "tinylid",
        revision: LID_REVISION,
        prefix: "",
        gzip_size: 3873157,
        gzip_hash: "bdbe2aa4284e50a3e925e9d691288dfc1a5e30ae17a4239683029a191ba773c5",
        size: 4438743,
        hash: "866dcbc28e0c02df2ef06bed564d0b94ccb7c680baa835fcc3f06ab01e7c123b",
    },
];

fn regular_file(path: &Path, size: usize) -> bool {
    fs::symlink_metadata(path).is_ok_and(|m| m.file_type().is_file() && m.len() == size as u64)
}

fn digest_matches(digest: &[u8], expected: &str) -> bool {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    if digest.len() != 32 || expected.len() != 64 {
        return false;
    }
    let expected = expected.as_bytes();
    digest.iter().enumerate().all(|(index, byte)| {
        expected[index * 2] == HEX[(byte >> 4) as usize]
            && expected[index * 2 + 1] == HEX[(byte & 15) as usize]
    })
}

fn matches(bytes: &[u8], size: usize, digest: &str) -> bool {
    bytes.len() == size && digest_matches(&Sha256::digest(bytes), digest)
}

/// Быстрая подсказка интерфейса, полная проверка перед загрузкой обязательна.
pub(crate) fn installed_hint(root: &Path) -> bool {
    ASSETS
        .iter()
        .all(|asset| regular_file(&root.join(asset.name), asset.size))
}

pub(crate) fn installed_languages(root: &Path) -> Vec<&'static str> {
    if !ASSETS[1..].iter().all(|asset| regular_file(&root.join(asset.name), asset.size)) {
        return Vec::new();
    }
    let installed: Vec<_> = PACKS.iter()
        .filter(|pack| regular_file(&root.join(pack.name), pack.size))
        .map(|pack| pack.name)
        .collect();
    crate::asr_tinyasr_language::TINY_LANGUAGES.iter()
        .filter(|row| installed.contains(&row.2))
        .map(|row| row.0)
        .collect()
}

fn verified_bytes_with(
    root: &Path,
    asset: &Asset,
    cancelled: &AtomicBool,
    offset: u64,
    total: u64,
    on_progress: &mut impl FnMut(ModelProgress),
) -> Result<Option<Vec<u8>>, String> {
    crate::asr::check_cancelled(cancelled)?;
    let path = root.join(asset.name);
    if !regular_file(&path, asset.size) {
        return Ok(None);
    }
    let file =
        fs::File::open(path).map_err(|e| format!("Не удалось открыть {}: {e}", asset.name))?;
    let mut data = Vec::with_capacity(asset.size);
    let mut reader = file.take((asset.size + 1) as u64);
    let mut buf = [0; 64 * 1024];
    let mut hashed = 0u64;
    loop {
        crate::asr::check_cancelled(cancelled)?;
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Не удалось проверить {}: {e}", asset.name))?;
        if n == 0 {
            break;
        }
        data.extend_from_slice(&buf[..n]);
        hashed = hashed.saturating_add(n as u64);
        on_progress(ModelProgress::Verify {
            bytes_done: offset.saturating_add(hashed).min(total),
            bytes_total: total,
        });
    }
    Ok(matches(&data, asset.size, asset.hash).then_some(data))
}

fn verified_bytes(
    root: &Path,
    asset: &Asset,
    cancelled: &AtomicBool,
) -> Result<Option<Vec<u8>>, String> {
    verified_bytes_with(root, asset, cancelled, 0, asset.size as u64, &mut |_| {})
}

pub(crate) fn load_bytes(root: &Path, language: Language, cancelled: &AtomicBool) -> Result<[Vec<u8>; 3], String> {
    let read = |asset: &Asset| {
        verified_bytes(root, asset, cancelled)?.ok_or_else(|| {
            format!(
                "Отсутствуют или повреждены проверенные веса TinyASR: {}",
                asset.name
            )
        })
    };
    let [weights, vad, lid] = assets(language);
    Ok([read(weights)?, read(vad)?, read(lid)?])
}

fn offline() -> bool {
    std::env::var("HF_HUB_OFFLINE").is_ok_and(|value| {
        matches!(
            value.to_ascii_lowercase().as_str(),
            "1" | "true" | "yes" | "on"
        )
    })
}

async fn cancellable<F: std::future::Future>(
    future: F,
    cancelled: &AtomicBool,
) -> Result<F::Output, String> {
    tokio::pin!(future);
    loop {
        crate::asr::check_cancelled(cancelled)?;
        tokio::select! {
            result = &mut future => return Ok(result),
            _ = tokio::time::sleep(Duration::from_millis(100)) => {},
        }
    }
}

const READ_TIMEOUT: Duration = Duration::from_secs(30);

pub(crate) async fn ensure(
    root: &Path,
    language: Language,
    cancelled: &AtomicBool,
    mut on_progress: impl FnMut(ModelProgress),
) -> Result<PathBuf, String> {
    fs::create_dir_all(root).map_err(|e| format!("Не удалось создать каталог TinyASR: {e}"))?;
    if !fs::symlink_metadata(root).is_ok_and(|m| m.file_type().is_dir()) {
        return Err("Каталог TinyASR должен быть обычным каталогом".into());
    }
    let files = assets(language);
    let verify_total: u64 = files.iter()
        .filter(|asset| regular_file(&root.join(asset.name), asset.size))
        .map(|asset| asset.size as u64)
        .sum();
    let mut verify_offset = 0u64;
    let mut missing = Vec::new();
    for asset in files {
        let existed = regular_file(&root.join(asset.name), asset.size);
        if verified_bytes_with(root, asset, cancelled, verify_offset, verify_total, &mut on_progress)?.is_some() {
            if existed { verify_offset = verify_offset.saturating_add(asset.size as u64); }
            continue;
        }
        if existed { verify_offset = verify_offset.saturating_add(asset.size as u64); }
        missing.push(asset);
    }
    if missing.is_empty() {
        return Ok(root.to_path_buf());
    }
    if offline() {
        return Err(format!(
            "TinyASR: автономный режим; нет проверенного файла {}",
            missing[0].name
        ));
    }
    let client = reqwest::Client::builder()
        .https_only(true)
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(20))
        .read_timeout(READ_TIMEOUT)
        .build()
        .map_err(|e| format!("Не удалось создать клиент TinyASR: {e}"))?;
    let download_total: u64 = missing.iter().map(|asset| asset.gzip_size as u64).sum();
    let mut download_done = 0u64;
    on_progress(ModelProgress::Download { bytes_done: 0, bytes_total: download_total });
    for asset in missing {
        let url = format!(
            "https://raw.githubusercontent.com/dkaraush/{}/{}/{}{}.gz",
            asset.repository, asset.revision, asset.prefix, asset.name
        );
        let request = client
            .get(url)
            .header(reqwest::header::ACCEPT_ENCODING, "identity")
            .send();
        let mut response = cancellable(request, cancelled)
            .await?
            .map_err(|e| format!("Не удалось загрузить {}: {e}", asset.name))?;
        if response.status() != reqwest::StatusCode::OK
            || response
                .content_length()
                .is_some_and(|n| n != asset.gzip_size as u64)
        {
            return Err(format!(
                "Сервер вернул неверный размер или статус {}",
                asset.name
            ));
        }
        let mut compressed = Vec::with_capacity(asset.gzip_size);
        while let Some(chunk) = cancellable(response.chunk(), cancelled)
            .await?
            .map_err(|e| format!("Ошибка загрузки {}: {e}", asset.name))?
        {
            if compressed.len().saturating_add(chunk.len()) > asset.gzip_size {
                return Err(format!("Архив {} имеет неверный размер", asset.name));
            }
            compressed.extend_from_slice(&chunk);
            on_progress(ModelProgress::Download {
                bytes_done: download_done.saturating_add(compressed.len() as u64).min(download_total),
                bytes_total: download_total,
            });
        }
        if !matches(&compressed, asset.gzip_size, asset.gzip_hash) {
            return Err(format!(
                "Контрольная сумма архива {} не совпадает",
                asset.name
            ));
        }
        let mut data = Vec::with_capacity(asset.size);
        let mut decoder = GzDecoder::new(&compressed[..]).take((asset.size + 1) as u64);
        let mut file_hash = Sha256::new();
        let mut buf = [0u8; 64 * 1024];
        let mut unpacked = 0u64;
        loop {
            crate::asr::check_cancelled(cancelled)?;
            let n = decoder.read(&mut buf).map_err(|e| format!("Не удалось распаковать {}: {e}", asset.name))?;
            if n == 0 { break; }
            data.extend_from_slice(&buf[..n]);
            file_hash.update(&buf[..n]);
            unpacked = unpacked.saturating_add(n as u64);
            on_progress(ModelProgress::Verify {
                bytes_done: unpacked.min(asset.size as u64),
                bytes_total: asset.size as u64,
            });
        }
        if data.len() != asset.size || !digest_matches(&file_hash.finalize(), asset.hash) {
            return Err(format!(
                "Контрольная сумма файла {} не совпадает",
                asset.name
            ));
        }
        download_done = download_done.saturating_add(asset.gzip_size as u64);
        crate::asr::check_cancelled(cancelled)?;
        // Никаких опубликованных неполных файлов и отдельных gzip-копий.
        let mut temporary = tempfile::NamedTempFile::new_in(root)
            .map_err(|e| format!("Не удалось создать временный файл: {e}"))?;
        temporary
            .write_all(&data)
            .and_then(|_| temporary.as_file().sync_all())
            .map_err(|e| format!("Не удалось сохранить {}: {e}", asset.name))?;
        crate::asr::check_cancelled(cancelled)?;
        temporary
            .persist(root.join(asset.name))
            .map_err(|e| format!("Не удалось опубликовать {}: {e}", asset.name))?;
    }
    Ok(root.to_path_buf())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn correct_length_does_not_make_a_corrupted_file_valid() {
        let root = tempfile::tempdir().unwrap();
        let asset = Asset {
            name: "test",
            repository: "",
            revision: "",
            prefix: "",
            gzip_size: 0,
            gzip_hash: "",
            size: 3,
            hash: "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        };
        let cancelled = AtomicBool::new(false);
        fs::write(root.path().join("test"), b"abc").unwrap();
        assert_eq!(
            verified_bytes(root.path(), &asset, &cancelled).unwrap(),
            Some(b"abc".to_vec())
        );
        fs::write(root.path().join("test"), b"def").unwrap();
        assert!(verified_bytes(root.path(), &asset, &cancelled)
            .unwrap()
            .is_none());
    }

    #[test]
    fn verification_reports_actual_hashed_bytes() {
        let root = tempfile::tempdir().unwrap();
        let asset = Asset {
            name: "test",
            repository: "",
            revision: "",
            prefix: "",
            gzip_size: 0,
            gzip_hash: "",
            size: 3,
            hash: "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        };
        let cancelled = AtomicBool::new(false);
        fs::write(root.path().join("test"), b"abc").unwrap();
        let mut events = Vec::new();
        verified_bytes_with(root.path(), &asset, &cancelled, 1, 4, &mut |progress| events.push(progress)).unwrap();
        assert_eq!(events.last(), Some(&ModelProgress::Verify { bytes_done: 4, bytes_total: 4 }));
    }
}
