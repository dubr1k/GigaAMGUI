use std::io::{ErrorKind, Write};
use std::path::Path;
use tauri_plugin_dialog::DialogExt;

pub(crate) const FILE_EXISTS: &str = "Файл уже существует. Выберите новое имя, чтобы не перезаписать его.";
const SAVE_FAILED: &str = "Не удалось сохранить файл. Проверьте права доступа и свободное место.";

pub(crate) fn write_new(path: &Path, bytes: &[u8]) -> Result<(), String> {
    if !path.is_absolute() || path.file_name().is_none() {
        return Err("Не удалось использовать выбранный путь для сохранения.".into());
    }
    let parent = path.parent().ok_or_else(|| SAVE_FAILED.to_string())?;
    let mut temporary = tempfile::NamedTempFile::new_in(parent).map_err(|_| SAVE_FAILED.to_string())?;
    temporary.write_all(bytes).map_err(|_| SAVE_FAILED.to_string())?;
    temporary.flush().map_err(|_| SAVE_FAILED.to_string())?;
    temporary.persist_noclobber(path).map_err(|error| {
        if error.error.kind() == ErrorKind::AlreadyExists {
            FILE_EXISTS.to_string()
        } else {
            SAVE_FAILED.to_string()
        }
    })?;
    Ok(())
}

/// Only the native dialog chooses a destination. The webview suggests a basename.
#[tauri::command]
pub async fn save_transcript_copy(app: tauri::AppHandle, name: String, text: String) -> Result<Option<String>, String> {
    let name = Path::new(&name).file_stem().and_then(|s| s.to_str()).unwrap_or("transcript");
    let (sender, receiver) = tokio::sync::oneshot::channel();
    app.dialog().file().set_file_name(format!("{name}.txt")).add_filter("TXT", &["txt"])
        .save_file(move |path| { let _ = sender.send(path); });
    let Some(selected) = receiver.await.map_err(|_| SAVE_FAILED.to_string())? else { return Ok(None) };
    let path = selected.into_path().map_err(|_| SAVE_FAILED.to_string())?.with_extension("txt");
    let saved = path.file_name().ok_or_else(|| SAVE_FAILED.to_string())?.to_string_lossy().into_owned();
    tauri::async_runtime::spawn_blocking(move || write_new(&path, text.as_bytes()))
        .await.map_err(|_| SAVE_FAILED.to_string())??;
    Ok(Some(saved))
}
