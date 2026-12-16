use super::catalog::{self, Package};
use reqwest::{redirect::Policy, Client, Response, StatusCode, Url};
use serde::Deserialize;
use std::io::Write;
use std::path::Path;
use std::time::Duration;

const LATEST: &str = "https://api.github.com/repos/dubr1k/GigaAMGUI/releases/latest";
const NETWORK: &str = "GitHub Releases недоступен. Проверьте соединение и повторите попытку.";
const STORE: &str = "Не удалось записать обновление. Проверьте свободное место и права доступа.";

pub fn allowed(url: &Url) -> bool {
    url.scheme() == "https"
        && url.username().is_empty()
        && url.password().is_none()
        && url.port().is_none()
        && matches!(
            url.host_str(),
            Some(
                "github.com"
                    | "api.github.com"
                    | "objects.githubusercontent.com"
                    | "release-assets.githubusercontent.com"
                    | "github-releases.githubusercontent.com"
            )
        )
}

async fn get(address: &str) -> Result<Response, String> {
    let url = Url::parse(address).map_err(|_| NETWORK)?;
    if !allowed(&url) {
        return Err(NETWORK.into());
    }
    Client::builder()
        .https_only(true)
        .redirect(Policy::custom(|attempt| {
            if attempt.previous().len() >= 10 || !allowed(attempt.url()) {
                attempt.error("Недопустимый адрес загрузки")
            } else {
                attempt.follow()
            }
        }))
        .user_agent("GigaAM-Updates/1")
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(Duration::from_secs(30))
        .build()
        .map_err(|_| NETWORK)?
        .get(url)
        .send()
        .await
        .map_err(|_| NETWORK.into())
}

async fn metadata(mut response: Response) -> Result<Vec<u8>, String> {
    if !response.status().is_success() {
        return Err(NETWORK.into());
    }
    let mut buffer = vec![];
    while let Some(chunk) = response.chunk().await.map_err(|_| NETWORK)? {
        if buffer.len() + chunk.len() > catalog::MAX_SIZE {
            return Err(NETWORK.into());
        }
        buffer.extend_from_slice(&chunk);
    }
    Ok(buffer)
}

pub async fn check(current: &str) -> Result<Option<Vec<u8>>, String> {
    let response = get(&format!(
        "{}/latest/download/gigaam-updates.json",
        catalog::RELEASES
    ))
    .await?;
    if response.status() != StatusCode::NOT_FOUND {
        return metadata(response).await.map(Some);
    }
    // Для старых релизов API может только подтвердить, что версия не новее.
    #[derive(Deserialize)]
    struct Release {
        tag_name: String,
    }
    let raw = metadata(get(LATEST).await?).await?;
    let release: Release = serde_json::from_slice(&raw).map_err(|_| NETWORK)?;
    let version = release.tag_name.strip_prefix('v').ok_or(NETWORK)?;
    if catalog::version(version)? > catalog::version(current)? {
        return Err("Для новой версии ещё нет подписанного каталога".into());
    }
    Ok(None)
}

pub async fn download(
    package: &Package,
    path: &Path,
    progress: impl Fn(u64),
) -> Result<(), String> {
    let mut response = get(&package.url()).await?;
    if response.status() != StatusCode::OK
        || response
            .content_length()
            .is_some_and(|len| len != package.size)
    {
        return Err(NETWORK.into());
    }
    let parent = path.parent().ok_or(STORE)?;
    std::fs::create_dir_all(parent).map_err(|_| STORE)?;
    let mut file = tempfile::NamedTempFile::new_in(parent).map_err(|_| STORE)?;
    let mut loaded = 0;
    let mut last = 0;
    while let Some(chunk) = response.chunk().await.map_err(|_| NETWORK)? {
        loaded += chunk.len() as u64;
        if loaded > package.size {
            return Err(NETWORK.into());
        }
        file.write_all(&chunk).map_err(|_| STORE)?;
        let percent = loaded * 100 / package.size;
        if percent != last {
            progress(percent);
            last = percent;
        }
    }
    file.as_file().sync_all().map_err(|_| STORE)?;
    package.verify_file(file.path())?;
    file.persist(path).map_err(|_| STORE)?;
    Ok(())
}
