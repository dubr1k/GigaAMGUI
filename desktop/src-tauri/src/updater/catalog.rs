//! Читаем ровно тот payload, который подписал scripts/release_catalog.py.
use base64::{engine::general_purpose::STANDARD, Engine};
use ring::{digest, signature};
use serde::Deserialize;
use std::io::Read;
use std::path::Path;

pub const KEY: &[u8] = include_bytes!("release.der");
pub const MAX_SIZE: usize = 512 * 1024;
pub const RELEASES: &str = "https://github.com/dubr1k/GigaAMGUI/releases";
const INVALID: &str = "Не удалось проверить подписанный каталог обновлений";
const CORRUPT: &str = "Размер или контрольная сумма пакета не совпадает с каталогом";

pub fn version(value: &str) -> Result<[u32; 4], String> {
    let (release, build) = value.split_once('-').unwrap_or((value, "0"));
    let parts: Vec<_> = release.split('.').collect();
    if parts.len() != 3 || build.len() != 1 {
        return Err(INVALID.into());
    }
    let mut result = [0; 4];
    for (slot, segment) in result.iter_mut().zip(parts.into_iter().chain([build])) {
        if segment.len() > 6 || !segment.bytes().all(|c| c.is_ascii_digit()) {
            return Err(INVALID.into());
        }
        *slot = segment.parse().map_err(|_| INVALID)?;
    }
    Ok(result)
}

#[derive(Deserialize)]
struct Envelope {
    payload: String,
    signature: String,
}

#[derive(Deserialize)]
struct Catalog {
    schema: u32,
    tag: String,
    issued: u64,
    expires: u64,
    notes: String,
    assets: Vec<Package>,
}

#[derive(Deserialize, Debug)]
pub struct Package {
    product: String,
    system: String,
    arch: String,
    variant: String,
    pub version: String,
    pub file: String,
    pub size: u64,
    pub sha256: String,
    #[serde(skip)]
    pub notes: String,
}

impl Package {
    pub fn url(&self) -> String {
        format!("{RELEASES}/download/v{}/{}", self.version, self.file)
    }

    pub fn verify_file(&self, path: &Path) -> Result<(), String> {
        if path.is_symlink() {
            return Err(CORRUPT.into());
        }
        let mut file = std::fs::File::open(path).map_err(|_| CORRUPT)?;
        let metadata = file.metadata().map_err(|_| CORRUPT)?;
        if !metadata.is_file() || metadata.len() != self.size {
            return Err(CORRUPT.into());
        }
        let mut digest = digest::Context::new(&digest::SHA256);
        let mut buffer = vec![0; 256 * 1024];
        loop {
            let count = file.read(&mut buffer).map_err(|_| CORRUPT)?;
            if count == 0 {
                break;
            }
            digest.update(&buffer[..count]);
        }
        let sum: String = digest
            .finish()
            .as_ref()
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect();
        if self.sha256 != sum {
            return Err(CORRUPT.into());
        }
        Ok(())
    }
}

pub fn select(
    raw: &[u8],
    key: &[u8],
    now: u64,
    os: &str,
    current: &str,
) -> Result<Option<Package>, String> {
    if raw.len() > MAX_SIZE {
        return Err(INVALID.into());
    }
    let envelope: Envelope = serde_json::from_slice(raw).map_err(|_| INVALID)?;
    let payload = STANDARD.decode(envelope.payload).map_err(|_| INVALID)?;
    let sig = STANDARD.decode(envelope.signature).map_err(|_| INVALID)?;
    signature::UnparsedPublicKey::new(&signature::RSA_PKCS1_2048_8192_SHA256, key)
        .verify(&payload, &sig)
        .map_err(|_| INVALID)?;
    let doc: Catalog = serde_json::from_slice(&payload).map_err(|_| INVALID)?;
    if doc.schema != 1
        || doc.issued == 0
        || doc.expires <= doc.issued
        || doc.expires - doc.issued > 366 * 86400
        || now < doc.issued.saturating_sub(3600)
        || now >= doc.expires
    {
        return Err("Проверьте системное время и срок действия каталога".into());
    }
    let file = match os {
        "linux" => "GigaAMGUI-Rust-Liquid-linux-x64.AppImage",
        "windows" => "GigaAMGUI-Rust-Liquid-windows-x64-setup.exe",
        _ => return Err("Нет совместимой сборки".into()),
    };
    let mut candidates = doc.assets.into_iter().filter(|a| {
        a.product == "rust-liquid" && a.system == os && a.arch == "x64" && a.variant == "online"
    });
    let mut package = candidates.next().ok_or("Нет совместимой сборки")?;
    if candidates.next().is_some()
        || package.file != file
        || package.size == 0
        || package.size > 1 << 31
        || package.sha256.len() != 64
        || !package.sha256.bytes().all(|c| c.is_ascii_hexdigit())
        || doc.tag != format!("v{}", package.version)
    {
        return Err(INVALID.into());
    }
    package.notes = doc.notes;
    Ok((version(&package.version)? > version(current)?).then_some(package))
}
