mod asr;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_zapformer;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_zapformer_assets;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_zapformer_stream;
mod llm;
mod live;
mod media_import;

#[cfg(target_os = "windows")]
fn is_running_under_wine() -> bool {
    use windows_sys::Win32::System::LibraryLoader::{GetModuleHandleA, GetProcAddress};

    // SAFETY: Both names are NUL-terminated, and ntdll remains loaded for the
    // lifetime of the process. The returned function pointer is not called.
    unsafe {
        let ntdll = GetModuleHandleA(b"ntdll.dll\0".as_ptr());
        !ntdll.is_null() && GetProcAddress(ntdll, b"wine_get_version\0".as_ptr()).is_some()
    }
}

#[cfg(any(target_os = "windows", test))]
fn configure_wine_drag_drop(config: &mut tauri::Config, is_wine: bool) {
    if is_wine {
        // Wry's WebView2 drag-drop handler calls RevokeDragDrop, which can
        // crash on Wine. The UI selects media through a dialog, not drop events.
        for window in &mut config.app.windows {
            window.drag_drop_enabled = false;
        }
    }
}

fn main() {
    let context = tauri::generate_context!();
    #[cfg(target_os = "windows")]
    let context = {
        let mut context = context;
        configure_wine_drag_drop(context.config_mut(), is_running_under_wine());
        context
    };

    tauri::Builder::default()
        .manage(asr::AsrState::default())
        .manage(llm::LlmState::default())
        .manage(live::LiveState::default())
        .manage(media_import::MediaImportState::default())
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![
            asr::list_models,
            asr::default_diarization_model,
            asr::transcribe,
            asr::cancel_transcription,
            llm::llm_process,
            llm::llm_cancel,
            llm::llm_tools,
            live::live_start,
            live::live_stop,
            live::live_cancel,
            media_import::import_media,
            media_import::cancel_media_import,
            media_import::release_media_import,
        ])
        .run(context)
        .expect("failed to run GigaAMGUI desktop application");
}

#[cfg(test)]
mod startup_tests {
    use super::*;

    fn context_with_varied_windows() -> tauri::Context {
        let mut context: tauri::Context = tauri::generate_context!();
        let mut enabled = context.config().app.windows[0].clone();
        enabled.label = "enabled".into();
        enabled.drag_drop_enabled = true;

        let mut disabled = enabled.clone();
        disabled.label = "disabled".into();
        disabled.drag_drop_enabled = false;

        let mut deferred = enabled.clone();
        deferred.label = "deferred".into();
        deferred.create = false;

        context.config_mut().app.windows = vec![enabled, disabled, deferred];
        context
    }

    #[test]
    fn non_wine_preserves_the_entire_configuration() {
        let mut context = context_with_varied_windows();
        let expected = context.config().clone();
        configure_wine_drag_drop(context.config_mut(), false);
        assert_eq!(*context.config(), expected);
    }

    #[test]
    fn wine_disables_drag_drop_for_each_window_without_other_changes() {
        let mut context = context_with_varied_windows();
        let mut expected = context.config().clone();
        for window in &mut expected.app.windows {
            window.drag_drop_enabled = false;
        }

        configure_wine_drag_drop(context.config_mut(), true);
        assert_eq!(*context.config(), expected);
    }

    #[cfg(target_os = "windows")]
    #[test]
    #[ignore = "requires native Windows"]
    fn detects_native_windows() {
        assert!(!is_running_under_wine());
    }

    #[cfg(target_os = "windows")]
    #[test]
    #[ignore = "requires Wine or CrossOver"]
    fn detects_wine() {
        assert!(is_running_under_wine());
    }
}
