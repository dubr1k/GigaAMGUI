use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};

const FIXTURE: &[u8] = include_bytes!("test-catalog.json");
fn fixture_key() -> Vec<u8> {
    STANDARD.decode("MIIBCgKCAQEAqqT1+v/LPEvHAZGK2TKz+8HbMjy/fuqGBc+/p5yNch1O9adbhHvy9OLosa2ffLRRM739wVaZlpMOmR5i4vXSJYtxAmQBo6s7lKAqZp9eqvi32julzIqvvS4FvlNqUqo2YYEI/54FJI9UrQOj5sxOxfBUCCo/qkRwxOjmtkYTKX2lpcqKDHM1WjjT3HybBqO9XSYgpuxxDQTzx4l62eHWYpigIRz4XuidQMmQmF45QAM6lB+ahqHRrp6qN7/V7GZlzHH+WgV8z/WCV1oI17+gj6R9zFTqgTadLVtdkDsddsTD/0qQanFuTcZxnQMyNcXvaBYp0ywNklSMuGfxQg2UJQIDAQAB").unwrap()
}
#[test]
fn signed_python_catalog_and_version_order() {
    let check = |os, current| catalog::select(FIXTURE, &fixture_key(), 12000, os, current);
    let package = check("linux", "3.9.9-2").unwrap().unwrap();
    assert_eq!(package.notes, "Описание");
    assert_eq!(package.url(), "https://github.com/dubr1k/GigaAMGUI/releases/download/v3.10.0/GigaAMGUI-Rust-Liquid-linux-x64.AppImage");
    assert!(check("windows", "3.9.0")
        .unwrap()
        .unwrap()
        .file
        .ends_with("-setup.exe"));
    assert!(check("linux", "3.10.0").unwrap().is_none());
    assert!(check("linux", "3.10.0-1").unwrap().is_none());
    assert!(check("macos", "3.9.0").is_err());
    for bad in [
        "1.2",
        "1.2.3-22",
        "1.2.3-beta",
        "+1.2.3",
        "1.2.3/../",
        "1.2.3.4",
    ] {
        assert!(catalog::version(bad).is_err());
    }
}

#[test]
fn refuses_invalid_signature_and_stale_catalog() {
    let check = |raw: &[u8], now| catalog::select(raw, &fixture_key(), now, "linux", "3.3.1");
    assert!(check(FIXTURE, 1000).is_err());
    assert!(check(FIXTURE, 40000000).is_err());
    assert!(catalog::select(FIXTURE, catalog::KEY, 12000, "linux", "3.3.1").is_err());
    let mut broken = FIXTURE.to_vec();
    broken[140] ^= 1;
    assert!(check(&broken, 12000).is_err());
}

#[test]
fn verifies_file_on_disk_before_installation() {
    let package = catalog::select(FIXTURE, &fixture_key(), 12000, "linux", "3.3.1")
        .unwrap()
        .unwrap();
    let dir = tempfile::tempdir().unwrap();
    let file = dir.path().join(&package.file);
    for (data, valid) in [
        ("fixture", true),
        ("fixturE", false),
        ("fixtur", false),
        ("fixtures", false),
    ] {
        std::fs::write(&file, data).unwrap();
        assert_eq!(package.verify_file(&file).is_ok(), valid);
    }
}

#[test]
fn only_follows_github_release_redirects() {
    for (address, valid) in [
        ("https://release-assets.githubusercontent.com/obj", true),
        ("https://github.com/download", true),
        ("http://github.com/download", false),
        ("https://github.com.evil.example", false),
        ("https://github.com@evil.example/a", false),
        ("https://evil.example@github.com/a", false),
        ("https://github.com:9090/", false),
        ("https://cdn.jsdelivr.net/download", false),
    ] {
        assert_eq!(
            network::allowed(&reqwest::Url::parse(address).unwrap()),
            valid
        );
    }
}

#[cfg(unix)]
#[test]
fn appimage_is_replaced_only_after_verification() {
    use std::os::unix::fs::PermissionsExt;
    let package = catalog::select(FIXTURE, &fixture_key(), 12000, "linux", "3.3.1")
        .unwrap()
        .unwrap();
    let dir = tempfile::tempdir().unwrap();
    let mut package = package;
    let app = dir.path().join("Giga AM.AppImage");
    let new = dir.path().join(&package.file);
    std::fs::write(&app, b"\x7fELF\x02\x01\x01\x00AI\x02old").unwrap();
    std::fs::write(&new, "broken!").unwrap();
    assert!(install::replace_image(&package, &new, &app, None).is_err());
    assert!(std::fs::read(&app).unwrap().ends_with(b"old"));
    std::fs::write(&new, "fixture").unwrap();
    assert!(install::replace_image(&package, &new, &app, None).is_err());
    assert!(std::fs::read(&app).unwrap().ends_with(b"old"));
    let data = b"\x7fELF\x02\x01\x01\x00AI\x02updated";
    std::fs::write(&new, data).unwrap();
    package.size = data.len() as u64;
    package.sha256 = "e4fa67f0f38dd0683c35c71ac2ae1125cedcb1259bf2d4ba47d67e5297d194bb".into();
    let failure = |_: &std::path::Path| Err(std::io::Error::other("test"));
    assert!(install::replace_image(&package, &new, &app, Some(failure)).is_err());
    assert!(std::fs::read(&app).unwrap().ends_with(b"old"));
    install::replace_image(&package, &new, &app, None).unwrap();
    assert_eq!(std::fs::read(&app).unwrap(), data);
    assert_ne!(app.metadata().unwrap().permissions().mode() & 0o100, 0);
    assert_eq!(std::fs::read_dir(dir.path()).unwrap().count(), 2);
}

#[test]
fn unrelated_file_is_not_an_appimage() {
    let dir = tempfile::tempdir().unwrap();
    let file = dir.path().join("other.AppImage");
    std::fs::write(&file, b"important file").unwrap();
    assert!(!install::is_image(&file));
}

#[test]
fn busy_gate_covers_transcription_live_import_and_llm() {
    let state = UpdateState::default();
    assert!(state.running().is_ok());
    state.installing.store(true, Ordering::SeqCst);
    assert!(state.running().is_err());
}

#[tokio::test]
#[ignore = "Требуется подключение к GitHub"]
async fn live_github_catalog() {
    if let Some(raw) = network::check(CURRENT).await.unwrap() {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_secs();
        catalog::select(&raw, catalog::KEY, now, "linux", CURRENT).unwrap();
    }
}
