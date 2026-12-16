//! Указатель на общую папку совместим с src/data_paths.py. Сами веса не переносим.
use serde_json::{json, Value};
use std::io::Write;
use std::path::{Path, PathBuf};
use tauri::{AppHandle, Manager};
use tauri_plugin_dialog::DialogExt;

const INVALID: &str = "Не удалось прочитать настройки каталога моделей";
const FAILED: &str = "Не удалось сохранить каталог моделей. Проверьте права на запись.";

fn locator(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(app
        .path()
        .config_dir()
        .map_err(|_| INVALID)?
        .join("GigaAMTranscriber")
        .join("data_directory.json"))
}

fn read(file: &Path) -> Result<Value, String> {
    match std::fs::read(file) {
        Ok(data) => serde_json::from_slice::<Value>(&data)
            .ok()
            .filter(Value::is_object)
            .ok_or_else(|| INVALID.into()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(json!({"schema":1})),
        Err(_) => Err(INVALID.into()),
    }
}

fn saved(file: &Path) -> Result<Option<PathBuf>, String> {
    let record = read(file)?;
    let path = |key: &str| {
        record[key]
            .as_str()
            .map(PathBuf::from)
            .filter(|p| p.is_absolute())
    };
    Ok(path("models_dir").or_else(|| path("data_dir").map(|p| p.join("models"))))
}

fn save(file: &Path, dir: &Path) -> Result<(), String> {
    if !dir.is_dir() || !dir.is_absolute() {
        return Err(FAILED.into());
    }
    let mut record = read(file)?;
    record["models_dir"] = Value::String(dir.to_str().ok_or(FAILED)?.to_owned());
    let _probe = tempfile::NamedTempFile::new_in(dir).map_err(|_| FAILED)?;
    let parent = file.parent().ok_or(FAILED)?;
    std::fs::create_dir_all(parent).map_err(|_| FAILED)?;
    let mut temp = tempfile::NamedTempFile::new_in(parent).map_err(|_| FAILED)?;
    temp.write_all(record.to_string().as_bytes())
        .map_err(|_| FAILED)?;
    temp.as_file().sync_all().map_err(|_| FAILED)?;
    temp.persist(file).map_err(|_| FAILED)?;
    Ok(())
}

pub struct Location {
    pub directory: PathBuf,
    pub shared: PathBuf,
    pub managed: bool,
}

fn environment(name: &str) -> Option<PathBuf> {
    std::env::var_os(name)
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
}

pub fn locate(app: &AppHandle) -> Result<Location, String> {
    let file = locator(app)?;
    let forced = environment("GIGAAM_MODELS_DIR")
        .or_else(|| environment("GIGAAM_DATA_DIR").map(|p| p.join("models")));
    let managed = forced.is_some();
    let selected = match forced {
        Some(dir) => Some(dir),
        None => saved(&file)?,
    };
    if let Some(directory) = selected {
        return Ok(Location {
            shared: directory.clone(),
            directory,
            managed,
        });
    }
    let shared = environment("GIGAAM_CONFIG_DIR")
        .unwrap_or_else(|| file.parent().unwrap().to_owned())
        .join("models");
    let legacy = app
        .path()
        .app_data_dir()
        .map_err(|_| INVALID)?
        .join("models");
    // У старых сборок нативные модели были в AppData приложения. Пока пользователь
    // не выбрал другую папку, продолжаем использовать имеющиеся там файлы.
    let directory = if legacy.is_dir() {
        legacy
    } else {
        shared.clone()
    };
    Ok(Location {
        directory,
        shared,
        managed,
    })
}

pub async fn choose(app: &AppHandle) -> Result<bool, String> {
    let current = locate(app)?;
    if current.managed {
        return Err("Папка задана переменными окружения".into());
    }
    let handle = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let picker = handle
            .dialog()
            .file()
            .set_title("Выберите общую папку моделей");
        let picker = if current.directory.is_dir() {
            picker.set_directory(current.directory)
        } else {
            picker
        };
        let Some(selected) = picker.blocking_pick_folder() else {
            return Ok(false);
        };
        let dir = selected.into_path().map_err(|_| FAILED)?;
        save(&locator(&handle)?, &dir)?;
        Ok(true)
    })
    .await
    .map_err(|_| FAILED)?
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn shares_the_python_locator_without_moving_old_files() {
        let temp = tempfile::tempdir().unwrap();
        let data = temp.path().join("data");
        let models = temp.path().join("Новые модели");
        let locator = temp.path().join("data_directory.json");
        std::fs::create_dir_all(data.join("models")).unwrap();
        std::fs::create_dir(&models).unwrap();
        let old_model = data.join("models/old.model");
        std::fs::write(&old_model, "local").unwrap();
        let original = serde_json::json!({"schema":1,"data_dir":data,"force_specialized":true});
        std::fs::write(&locator, original.to_string()).unwrap();
        assert_eq!(saved(&locator).unwrap(), Some(data.join("models")));
        save(&locator, &models).unwrap();
        let record = read(&locator).unwrap();
        assert_eq!(record["data_dir"], original["data_dir"]);
        assert_eq!(record["force_specialized"], true);
        assert_eq!(saved(&locator).unwrap(), Some(models.clone()));
        assert_eq!(std::fs::read_to_string(&old_model).unwrap(), "local");
        assert_eq!(std::fs::read_dir(models).unwrap().count(), 0);
    }

    #[test]
    fn preserves_settings_when_selection_cannot_be_saved() {
        let temp = tempfile::tempdir().unwrap();
        let locator = temp.path().join("data_directory.json");
        assert_eq!(saved(&locator).unwrap(), None);
        save(&locator, temp.path()).unwrap();
        let original = std::fs::read(&locator).unwrap();
        assert!(save(&locator, &locator).is_err());
        assert_eq!(std::fs::read(&locator).unwrap(), original);
        std::fs::write(&locator, "invalid").unwrap();
        assert!(save(&locator, temp.path()).is_err());
        assert_eq!(std::fs::read_to_string(&locator).unwrap(), "invalid");
    }
}
