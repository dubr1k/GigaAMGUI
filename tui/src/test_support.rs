use crate::{app::App, lifecycle::ConnectionState};

/// Unit scenarios after handshake. Connection tests use App::default explicitly.
pub(crate) fn ready_app() -> App {
    let mut app = App::default();
    app.connection.state = ConnectionState::Ready;
    app.connection.capabilities = [
        "resolve_inputs",
        "asr",
        "llm",
        "compact_completed",
        "tinyasr_language",
        "timeline_chunks_v1",
        "playback_v1",
        "live_local_capture_v1",
    ]
    .into_iter()
    .map(str::to_owned)
    .collect();
    app.worker_stopped = false;
    app
}

/// Old worker handshake lacking timeline_chunks_v1, playback_v1 and live_local_capture_v1.
pub(crate) fn legacy_ready_app() -> App {
    let mut app = App::default();
    app.connection.state = ConnectionState::Ready;
    app.connection.capabilities = ["resolve_inputs", "asr", "llm"]
        .into_iter()
        .map(str::to_owned)
        .collect();
    app.worker_stopped = false;
    app
}
