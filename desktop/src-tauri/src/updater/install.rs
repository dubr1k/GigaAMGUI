use super::catalog::Package;
use std::path::Path;
use tauri::AppHandle;

#[cfg(any(target_os = "linux", test))]
pub(super) fn is_image(path: &Path) -> bool {
    use std::io::Read;
    let mut header = [0; 11];
    path.is_absolute()
        && !path.is_symlink()
        && path.is_file()
        && std::fs::File::open(path)
            .and_then(|mut f| f.read_exact(&mut header))
            .is_ok()
        && &header[..4] == b"\x7fELF"
        && &header[8..] == b"AI\x02"
}

#[cfg(target_os = "linux")]
fn image_path(app: &AppHandle) -> Option<std::path::PathBuf> {
    use tauri::Manager;
    // Одна переменная APPIMAGE ещё не означает, что запущен AppImage.
    let env = app.env();
    let mount = std::path::PathBuf::from(env.appdir?);
    let path = std::path::PathBuf::from(env.appimage?);
    let exe = std::env::current_exe().ok()?;
    (mount.file_name()?.to_str()?.starts_with(".mount_")
        && exe.starts_with(mount)
        && is_image(&path))
    .then_some(path)
}

pub fn supported(_app: &AppHandle) -> bool {
    if cfg!(debug_assertions) || !cfg!(target_arch = "x86_64") {
        return false;
    }
    #[cfg(target_os = "linux")]
    return image_path(_app).is_some();
    #[cfg(not(target_os = "linux"))]
    cfg!(target_os = "windows")
}

#[cfg(any(target_os = "linux", all(unix, test)))]
pub(super) fn replace_image(
    package: &Package,
    source: &Path,
    image: &Path,
    restart: Option<fn(&Path) -> std::io::Result<()>>,
) -> Result<(), String> {
    use std::fs;
    use std::os::unix::fs::PermissionsExt;
    const FAILED: &str = "Не удалось заменить AppImage. Проверьте права на папку приложения.";
    if !is_image(image) {
        return Err("Не удалось определить установленный AppImage".into());
    }
    let dir = tempfile::tempdir_in(image.parent().ok_or(FAILED)?).map_err(|_| FAILED)?;
    let incoming = dir.path().join("incoming");
    let previous = dir.path().join("previous");
    fs::copy(source, &incoming).map_err(|_| FAILED)?;
    // Проверяем именно те байты, которые станут исполняемыми.
    package.verify_file(&incoming)?;
    fs::set_permissions(&incoming, fs::Permissions::from_mode(0o755)).map_err(|_| FAILED)?;
    if !is_image(&incoming) {
        return Err("Пакет не является AppImage".into());
    }
    if restart.is_some() {
        fs::hard_link(image, &previous).map_err(|_| FAILED)?;
    }
    fs::rename(&incoming, image).map_err(|_| FAILED)?;
    if restart.is_some_and(|launch| launch(image).is_err()) {
        fs::rename(&previous, image).map_err(|_| FAILED)?;
        return Err("Не удалось запустить обновление, восстановлена предыдущая версия".into());
    }
    Ok(())
}

#[cfg(target_os = "linux")]
fn relaunch(path: &Path) -> std::io::Result<()> {
    std::process::Command::new(path)
        .env_remove("APPDIR")
        .env_remove("APPIMAGE")
        .spawn()
        .map(|_| ())
}

pub fn run(
    _app: &AppHandle,
    package: &Package,
    source: &Path,
    _restart: bool,
) -> Result<(), String> {
    package.verify_file(source)?;
    #[cfg(target_os = "linux")]
    return replace_image(
        package,
        source,
        &image_path(_app).ok_or("Запустите установленный AppImage")?,
        if _restart { Some(relaunch) } else { None },
    );
    #[cfg(target_os = "windows")]
    return std::process::Command::new(source)
        .spawn()
        .map(|_| ())
        .map_err(|_| "Не удалось запустить установщик".into());
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    Err("Для этой платформы используйте GigaAM Liquid".into())
}
