//! Один общий с Python профиль весов; URL и контрольные суммы зафиксированы.
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::time::Duration;

use flate2::read::GzDecoder;
use sha2::{Digest, Sha256};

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

fn matches(bytes: &[u8], size: usize, digest: &str) -> bool {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    if bytes.len() != size || digest.len() != 64 {
        return false;
    }
    let expected = digest.as_bytes();
    Sha256::digest(bytes)
        .iter()
        .enumerate()
        .all(|(index, byte)| {
            expected[index * 2] == HEX[(byte >> 4) as usize]
                && expected[index * 2 + 1] == HEX[(byte & 15) as usize]
        })
}

/// Быстрая подсказка интерфейса, полная проверка перед загрузкой обязательна.
pub(crate) fn installed_hint(root: &Path) -> bool {
    ASSETS
        .iter()
        .all(|asset| regular_file(&root.join(asset.name), asset.size))
}

fn verified_bytes(
    root: &Path,
    asset: &Asset,
    cancelled: &AtomicBool,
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
    loop {
        crate::asr::check_cancelled(cancelled)?;
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Не удалось проверить {}: {e}", asset.name))?;
        if n == 0 {
            break;
        }
        data.extend_from_slice(&buf[..n]);
    }
    Ok(matches(&data, asset.size, asset.hash).then_some(data))
}

pub(crate) fn load_bytes(root: &Path, cancelled: &AtomicBool) -> Result<[Vec<u8>; 3], String> {
    let read = |asset: &Asset| {
        verified_bytes(root, asset, cancelled)?.ok_or_else(|| {
            format!(
                "Отсутствуют или повреждены проверенные веса TinyASR: {}",
                asset.name
            )
        })
    };
    Ok([read(&ASSETS[0])?, read(&ASSETS[1])?, read(&ASSETS[2])?])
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

pub(crate) async fn ensure(
    root: &Path,
    cancelled: &AtomicBool,
    mut on_download: impl FnMut(),
) -> Result<PathBuf, String> {
    fs::create_dir_all(root).map_err(|e| format!("Не удалось создать каталог TinyASR: {e}"))?;
    if !fs::symlink_metadata(root).is_ok_and(|m| m.file_type().is_dir()) {
        return Err("Каталог TinyASR должен быть обычным каталогом".into());
    }
    let client = reqwest::Client::builder()
        .https_only(true)
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(20))
        .timeout(Duration::from_secs(120))
        .build()
        .map_err(|e| format!("Не удалось создать клиент TinyASR: {e}"))?;
    for asset in &ASSETS {
        if verified_bytes(root, asset, cancelled)?.is_some() {
            continue;
        }
        if offline() {
            return Err(format!(
                "TinyASR: автономный режим; нет проверенного файла {}",
                asset.name
            ));
        }
        on_download();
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
        }
        if !matches(&compressed, asset.gzip_size, asset.gzip_hash) {
            return Err(format!(
                "Контрольная сумма архива {} не совпадает",
                asset.name
            ));
        }
        let mut data = Vec::with_capacity(asset.size);
        GzDecoder::new(&compressed[..])
            .take((asset.size + 1) as u64)
            .read_to_end(&mut data)
            .map_err(|e| format!("Не удалось распаковать {}: {e}", asset.name))?;
        if !matches(&data, asset.size, asset.hash) {
            return Err(format!(
                "Контрольная сумма файла {} не совпадает",
                asset.name
            ));
        }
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
}
