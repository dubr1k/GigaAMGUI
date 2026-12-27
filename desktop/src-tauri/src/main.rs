mod api_schema;
mod asr;
// Exercise the shared long-recording decoder on non-release hosts as well.
#[cfg(all(test, not(any(target_os = "linux", target_os = "windows"))))]
mod asr_long_ffmpeg;
mod asr_long_private_temp;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_tinyasr;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_tinyasr_assets;
mod asr_tinyasr_language;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_zapformer;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_zapformer_assets;
#[cfg(any(target_os = "linux", target_os = "windows"))]
mod asr_zapformer_stream;
mod bundled_ffmpeg;
mod llm;
mod live;
mod media_import;
mod model_storage;
mod playback;
mod result_video;
mod video_stream;
mod save_copy;
mod transcript;
mod updater;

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
    let mut context = tauri::generate_context!();
    #[cfg(target_os = "windows")]
    configure_wine_drag_drop(context.config_mut(), is_running_under_wine());
    let video = result_video::VideoState::new(context.config_mut());

    tauri::Builder::default()
        .manage(asr::AsrState::default())
        .manage(updater::UpdateState::default())
        .on_window_event(|window, event| {
            updater::on_window_event(window, event);
            if matches!(event, tauri::WindowEvent::Destroyed) && window.label() == "main" {
                use tauri::Manager;
                window.state::<result_video::VideoState>().shutdown();
                window.state::<playback::PlaybackState>().shutdown();
                window.state::<media_import::MediaImportState>().shutdown();
            }
        })
        .manage(llm::LlmState::default())
        .manage(live::LiveState::default())
        .manage(media_import::MediaImportState::default())
        .manage(playback::PlaybackState::default())
        .manage(video)
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![
            api_schema::api_schema_download,
            updater::app_update,
            updater::cancel_update,
            asr::list_models,
            asr::model_storage,
            asr::download_model,
            asr::default_diarization_model,
            asr::available_diarization_models,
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
            media_import::retain_media_import,
            transcript::get_transcript_page,
            save_copy::save_transcript_copy,
            playback::play_at,
            playback::pause_playback,
            playback::stop_playback,
            playback::rebind_playback_source,
            playback::close_playback,
            result_video::open_result_video,
            result_video::release_result_video,
            result_video::export_video_clip,
        ])
        .run(context)
        .expect("failed to run GigaAMGUI desktop application");
}

#[cfg(test)]
mod startup_tests {
    use super::*;

    fn context_with_varied_windows() -> tauri::Config {
        let mut config = tauri::Config::default();
        let mut enabled = tauri::utils::config::WindowConfig::default();
        enabled.label = "enabled".into();
        enabled.drag_drop_enabled = true;

        let mut disabled = enabled.clone();
        disabled.label = "disabled".into();
        disabled.drag_drop_enabled = false;

        let mut deferred = enabled.clone();
        deferred.label = "deferred".into();
        deferred.create = false;

        config.app.windows = vec![enabled, disabled, deferred];
        config
    }

    #[test]
    fn non_wine_preserves_the_entire_configuration() {
        let mut config = context_with_varied_windows();
        let expected = config.clone();
        configure_wine_drag_drop(&mut config, false);
        assert_eq!(config, expected);
    }

    #[test]
    fn wine_disables_drag_drop_for_each_window_without_other_changes() {
        let mut config = context_with_varied_windows();
        let mut expected = config.clone();
        for window in &mut expected.app.windows {
            window.drag_drop_enabled = false;
        }

        configure_wine_drag_drop(&mut config, true);
        assert_eq!(config, expected);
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
