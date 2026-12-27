mod catalog;
mod network;
#[cfg(test)]
mod tests;

mod install;
use serde::Serialize;
use std::io::{Read, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tauri::{AppHandle, Emitter, Manager, WindowEvent};

const CURRENT: &str = env!("CARGO_PKG_VERSION");
const CACHE: &str = "Не удалось открыть хранилище обновлений";
const BUSY: &str = "Дождитесь завершения текущего задания";
const MISSING: &str = "Сначала проверьте наличие обновлений";

#[derive(Default)]
pub struct UpdateState {
    operation: tokio::sync::Mutex<()>,
    cancelled: AtomicBool,
    scheduled: AtomicBool,
    installing: AtomicBool,
}

impl UpdateState {
    pub fn running(&self) -> Result<(), String> {
        if self.installing.load(Ordering::SeqCst) {
            Err("Выполняется установка обновления".into())
        } else {
            Ok(())
        }
    }
}

pub fn ensure_running(app: &AppHandle) -> Result<(), String> {
    app.state::<UpdateState>().running()
}

#[derive(Default, Serialize)]
pub struct Status {
    current: &'static str,
    supported: bool,
    version: Option<String>,
    notes: String,
    size: u64,
    ready: bool,
    scheduled: bool,
}

fn select(raw: &[u8]) -> Result<Option<catalog::Package>, String> {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|_| "Проверьте системное время")?;
    catalog::select(
        raw,
        catalog::KEY,
        now.as_secs(),
        std::env::consts::OS,
        CURRENT,
    )
}

fn cached(path: &Path) -> Result<Option<catalog::Package>, String> {
    if !path.is_file() || path.is_symlink() {
        return Ok(None);
    }
    let mut raw = vec![];
    std::fs::File::open(path)
        .map_err(|_| CACHE)?
        .take(catalog::MAX_SIZE as u64 + 1)
        .read_to_end(&mut raw)
        .map_err(|_| CACHE)?;
    select(&raw)
}

fn install_idle(
    app: &AppHandle,
    state: &UpdateState,
    package: &catalog::Package,
    path: &Path,
    restart: bool,
) -> Result<(), String> {
    // Новые задания также проверяют флаг сразу после занятия своего слота.
    state.installing.store(true, Ordering::SeqCst);
    let result = if app.state::<crate::asr::AsrState>().busy()
        || app.state::<crate::live::LiveState>().busy()
        || app.state::<crate::llm::LlmState>().busy()
        || app.state::<crate::media_import::MediaImportState>().busy()
        || app.state::<crate::result_video::VideoState>().exporting()
    {
        Err(BUSY.into())
    } else {
        install::run(app, package, path, restart)
    };
    if result.is_err() {
        state.installing.store(false, Ordering::SeqCst);
    } else {
        state.scheduled.store(false, Ordering::SeqCst);
        app.exit(0);
    }
    result
}

async fn perform(app: &AppHandle, action: &str) -> Result<Status, String> {
    let state = app.state::<UpdateState>();
    let _operation = state.operation.try_lock().map_err(|_| BUSY)?;
    state.running()?;
    let mut status = Status {
        current: CURRENT,
        supported: install::supported(app),
        ..Status::default()
    };
    if !status.supported {
        return if action == "status" {
            Ok(status)
        } else {
            Err("Нет совместимой сборки".into())
        };
    }
    let dir = app
        .path()
        .app_cache_dir()
        .map_err(|_| CACHE)?
        .join("updates");
    let manifest = dir.join("gigaam-updates.json");
    let package = if action == "check" {
        let raw = network::check(CURRENT).await?;
        let package = raw.as_deref().map(select).transpose()?.flatten();
        if let (Some(bytes), Some(_)) = (raw, &package) {
            std::fs::create_dir_all(&dir).map_err(|_| CACHE)?;
            let mut file = tempfile::NamedTempFile::new_in(&dir).map_err(|_| CACHE)?;
            file.write_all(&bytes).map_err(|_| CACHE)?;
            file.persist(&manifest).map_err(|_| CACHE)?;
        }
        state.scheduled.store(false, Ordering::SeqCst);
        package
    } else if action == "status" {
        cached(&manifest).unwrap_or(None)
    } else {
        cached(&manifest)?
    };
    let Some(package) = package else {
        if action != "check" && action != "status" {
            return Err(MISSING.into());
        }
        // Пакет с установленной или просроченной версией больше не пригодится.
        for file in [
            "gigaam-updates.json",
            "GigaAMGUI-Rust-Liquid-windows-x64-setup.exe",
            "GigaAMGUI-Rust-Liquid-linux-x64.AppImage",
        ] {
            let _ = std::fs::remove_file(dir.join(file));
        }
        return Ok(status);
    };
    let path = dir.join(&package.file);
    if action == "download" && package.verify_file(&path).is_err() {
        state.cancelled.store(false, Ordering::SeqCst);
        let download = network::download(&package, &path, |percent| {
            let _ = app.emit("update-progress", percent);
        });
        tokio::pin!(download);
        loop {
            tokio::select! {
                result = &mut download => {result?; break;}
                _ = tokio::time::sleep(Duration::from_millis(100)) => {
                    if state.cancelled.load(Ordering::SeqCst) { return Err("Загрузка отменена".into()); }
                }
            }
        }
    }
    match action {
        "install" | "exit" => install_idle(app, &state, &package, &path, action == "install")?,
        "schedule" => {
            package.verify_file(&path)?;
            state.scheduled.store(true, Ordering::SeqCst);
        }
        "unschedule" => state.scheduled.store(false, Ordering::SeqCst),
        "status" | "check" | "download" => {}
        _ => return Err("Неизвестная команда обновления".into()),
    }
    status.ready = package.verify_file(&path).is_ok();
    status.version = Some(package.version);
    status.notes = package.notes;
    status.size = package.size;
    status.scheduled = state.scheduled.load(Ordering::SeqCst);
    Ok(status)
}

#[tauri::command]
pub async fn app_update(app: AppHandle, action: String) -> Result<Status, String> {
    if action == "exit" {
        return Err("Недоступная команда".into());
    }
    perform(&app, &action).await
}

#[tauri::command]
pub fn cancel_update(state: tauri::State<'_, UpdateState>) {
    state.cancelled.store(true, Ordering::SeqCst);
}

pub fn on_window_event(window: &tauri::Window, event: &WindowEvent) {
    if let WindowEvent::CloseRequested { api, .. } = event {
        let state = window.state::<UpdateState>();
        if state.installing.load(Ordering::SeqCst) {
            api.prevent_close();
        } else if state.scheduled.swap(false, Ordering::SeqCst) {
            api.prevent_close();
            let app = window.app_handle().clone();
            tauri::async_runtime::spawn(async move {
                if let Err(message) = perform(&app, "exit").await {
                    let _ = app.emit("update-error", message);
                }
            });
        }
    }
}
