use super::*;
use crate::transcript::{self, ResultSource, SegmentSource};
use gigastt_core::inference::WordInfo;
use serde_json::{json, Value};
use std::fs;
use std::process::Command as Process;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

#[test]
fn rejects_empty_reversed_and_out_of_bounds_clips() {
    for (start, end) in [(0, 0), (1, 0), (0, 1001), (500, u64::MAX)] {
        assert_eq!(validate_interval(start, end, 1000).unwrap_err(), INVALID);
    }
    assert!(validate_interval(0, 1000, 1000).is_ok());
}

use crate::bundled_ffmpeg::test_binary;

fn fixture(binary: &Path, root: &Path, name: &str, cover: bool) -> PathBuf {
    let output = root.join(name);
    // The LGPL application build deliberately has no synthetic input
    // generator. Use a separate full build to create test sources.
    let generator = std::env::var_os("GIGAAM_TEST_GENERATOR").unwrap_or_else(|| binary.as_os_str().to_owned());
    let mut command = Process::new(generator);
    command.args(["-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=8",
        "-f", "lavfi", "-i", "testsrc2=size=480x270:rate=25:duration=8", "-map", "1:v", "-map", "0:a", "-c:a", "aac"]);
    if cover {
        command.args(["-frames:v", "1", "-c:v", "mjpeg", "-disposition:v", "attached_pic"]);
    } else {
        command.args(["-c:v", "libx264", "-g", "100", "-preset", "ultrafast", "-movflags", "+faststart"]);
    }
    assert!(command.args(["-f", "mp4"]).arg(&output).status().unwrap().success());
    output
}

fn register(id: &str, path: PathBuf) -> Value {
    let mut segments = vec![SegmentSource {
        text: "Встреча начинается сейчас.".into(), start_ms: 0, end_ms: 3000, speaker: None,
        words: vec![WordInfo::new("Встреча", 0.1, 0.9, 0.95, None), WordInfo::new("начинается", 1.15, 2.0, 0.95, None),
            WordInfo::new("сейчас", 2.2, 2.8, 0.95, None)],
    }, SegmentSource { text: "Проверяем синхронизацию с записью.".into(), start_ms: 3000, end_ms: 4200, speaker: None, words: vec![] }];
    for i in 0..18 {
        let start = 4200 + i * 200;
        segments.push(SegmentSource {
            text: format!("Фрагмент {}. Сверяем текст с записью и отмечаем важные моменты обсуждения.", i + 1),
            start_ms: start, end_ms: start + 200, speaker: None, words: vec![],
        });
    }
    let text = segments.iter().map(|s| s.text.as_str()).collect::<Vec<_>>().join("\n\n");
    let result = json!({"input_path": path.file_name().unwrap().to_string_lossy(), "file_id": id, "transcript": text, "outputs": []});
    transcript::register_batch(vec![ResultSource { file_id: id.into(), path, duration_ms: 8000, segments, languages: vec![] }]);
    result
}

fn verify_clip(output: &Path, expected_seconds: f64) {
    let probe = Process::new("ffprobe").args(["-v", "error", "-show_entries", "stream=codec_name,duration", "-of", "json"])
        .arg(output).output().unwrap();
    assert!(probe.status.success());
    let result: Value = serde_json::from_slice(&probe.stdout).unwrap();
    eprintln!("MP4 streams: {result}");
    let streams = result["streams"].as_array().unwrap();
    assert_eq!(streams.len(), 2);
    for (stream, codec) in streams.iter().zip(["mpeg4", "aac"]) {
        assert_eq!(stream["codec_name"], codec);
        let duration = stream["duration"].as_str().unwrap().parse::<f64>().unwrap();
        assert!((duration - expected_seconds).abs() <= 0.06, "{duration}");
    }
}

#[tokio::test]
#[ignore = "requires GIGAAM_TEST_FFMPEG and ffprobe"]
async fn real_tracks_range_stream_and_frame_accurate_export() {
    let binary = test_binary();
    let dir = tempfile::tempdir().unwrap();
    let source = fixture(&binary.0, dir.path(), "источник.m4a", false);
    let original = fs::read(&source).unwrap();
    let id = "video-real";
    register(id, source.clone());
    register("audio-cover", fixture(&binary.0, dir.path(), "cover.mp4", true));
    let state = VideoState::new(&mut tauri::Config::default());
    assert!(open(&state, binary.clone(), "audio-cover".into(), 1).await.unwrap().is_none());
    let url = open(&state, binary.clone(), id.into(), 2).await.unwrap().unwrap();
    let partial = reqwest::Client::builder().no_proxy().build().unwrap().get(&url)
        .header("Range", "bytes=12-43").send().await.unwrap();
    assert_eq!(partial.status(), 206);
    assert_eq!(partial.headers()["Content-Type"], "video/mp4");
    assert_eq!(partial.bytes().await.unwrap().as_ref(), &original[12..44]);
    // An unsupported container still has seekable audio. The requested range
    // starts in the middle of a millisecond and several seconds into playback.
    let client = reqwest::Client::builder().no_proxy().build().unwrap();
    let audio = format!("{url}/audio");
    let header = client.get(&audio).header("Range", "bytes=0-43").send().await.unwrap();
    assert_eq!(header.status(), 206);
    assert_eq!(header.headers()["Content-Type"], "audio/wav");
    let header = header.bytes().await.unwrap();
    assert_eq!(&header[..4], b"RIFF");
    assert_eq!(u32::from_le_bytes(header[40..].try_into().unwrap()), 8000 * 64);
    let payload = client.get(&audio).header("Range", "bytes=192048-192559").send().await.unwrap();
    assert_eq!(payload.status(), 206);
    let payload = payload.bytes().await.unwrap();
    assert_eq!(payload.len(), 512);
    assert!(payload.chunks_exact(4).any(|s| f32::from_le_bytes(s.try_into().unwrap()).abs() > 0.06));
    let mut current = state.stream.as_ref().unwrap().current();
    let lease = current.borrow().clone().unwrap();
    let output = dir.path().join("clip.mp4");
    write_clip(prepare(binary.clone(), &lease).unwrap(), &mut current, &output, 1150, 2800).await.unwrap();
    verify_clip(&output, 1.65);
    // A copy from the preceding keyframe can have the correct duration but
    // show the wrong scene. Decode the reference linearly, without input seek.
    let generator = std::env::var_os("GIGAAM_TEST_GENERATOR").unwrap_or_else(|| binary.0.as_os_str().to_owned());
    let frame = |path: &Path, time: &str| {
        let decoded = Process::new(&generator).args(["-nostdin", "-loglevel", "error", "-i"]).arg(path)
            .args(["-ss", time, "-frames:v", "1", "-pix_fmt", "yuv420p", "-f", "rawvideo", "pipe:1"]).output().unwrap();
        assert!(decoded.status.success());
        assert_eq!(decoded.stdout.len(), 480 * 270 * 3 / 2);
        decoded.stdout
    };
    let actual = frame(&output, "0");
    let difference = |reference: Vec<u8>| actual.iter().zip(reference).map(|(a, b)| a.abs_diff(b) as u64).sum::<u64>();
    let selected = difference(frame(&source, "1150ms"));
    let first = difference(frame(&source, "0"));
    eprintln!("First frame YUV error against selected offset: {selected}; against original keyframe: {first}");
    assert!(2 * selected < first);
    for path in [&source, &output] {
        assert_eq!(write_clip(prepare(binary.clone(), &lease).unwrap(), &mut current, path, 0, 100).await.unwrap_err(), EXISTS);
    }
    assert_eq!(fs::read(&source).unwrap(), original);
    let cancelled = dir.path().join("cancelled.mp4");
    state.revoke(id, Some(2));
    assert_eq!(write_clip(prepare(binary, &lease).unwrap(), &mut current, &cancelled, 0, 500).await.unwrap_err(), STALE);
    assert!(!cancelled.exists());
    assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 3);
    state.shutdown();
    transcript::remove(id);
    transcript::remove("audio-cover");
}

// Drive the actual Result DOM in a clean browser profile. Only the Tauri IPC
// transport and native save dialog are replaced: every media read and MP4
// write below goes through the same Rust implementation as the app.
#[tokio::test]
#[ignore = "requires GIGAAM_TEST_FFMPEG, ffprobe, Chrome and GIGAAM_TEST_PLAYWRIGHT"]
async fn rendered_result_video() {
    let binary = test_binary();
    let dir = tempfile::tempdir().unwrap();
    let source = fixture(&binary.0, dir.path(), "Собрание.mp4", false);
    let legacy = dir.path().join("Видео.avi");
    let generator = std::env::var_os("GIGAAM_TEST_GENERATOR").unwrap_or_else(|| binary.0.as_os_str().to_owned());
    assert!(Process::new(generator).args(["-nostdin", "-loglevel", "error", "-i"]).arg(&source)
        .args(["-c:v", "mpeg4", "-c:a", "pcm_s16le", "-f", "avi"]).arg(&legacy).status().unwrap().success());
    let files = [register("browser-video", source),
        register("browser-audio", fixture(&binary.0, dir.path(), "Аудио с обложкой.mp4", true)),
        register("browser-legacy", legacy)];
    if let Some(output) = std::env::var_os("GIGAAM_TEST_SCREENSHOTS") {
        let root = PathBuf::from(output).join("fixture");
        fs::create_dir_all(&root).unwrap();
        fs::copy(dir.path().join("Собрание.mp4"), root.join("input.mp4")).unwrap();
        fs::write(root.join("result.json"), json!({"files": [&files[0]]}).to_string()).unwrap();
        let page = transcript::get_transcript_page("browser-video".into(), None, None).unwrap();
        fs::write(root.join("page.json"), serde_json::to_vec(&page).unwrap()).unwrap();
    }
    let mut config: tauri::Config = serde_json::from_str(include_str!("../../tauri.conf.json")).unwrap();
    let state = VideoState::new(&mut config);
    let script = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../tests/test_rust_liquid_video_browser.mjs");
    let mut node = Command::new("node").arg(script).env("GIGAAM_TEST_RESULT", json!({"files": files}).to_string())
        .env("GIGAAM_TEST_CSP", config.app.security.csp.unwrap().to_string())
        .stdin(Stdio::piped()).stdout(Stdio::piped()).kill_on_drop(true).spawn().unwrap();
    let mut input = node.stdin.take().unwrap();
    let mut lines = BufReader::new(node.stdout.take().unwrap()).lines();
    let output = dir.path().join("browser.mp4");
    while let Some(line) = lines.next_line().await.unwrap() {
        let message: Value = serde_json::from_str(&line).unwrap();
        let args = &message["args"];
        let id = args["fileId"].as_str().unwrap();
        let ticket = args["ticket"].as_u64().unwrap_or_default();
        let value = match message["command"].as_str().unwrap() {
            "get_transcript_page" => json!(transcript::get_transcript_page(id.into(), None, None).unwrap()),
            "open_result_video" => json!(open(&state, binary.clone(), id.into(), ticket).await.unwrap()),
            "release_result_video" => { state.revoke(id, Some(ticket)); Value::Null }
            "export_video_clip" => {
                let mut current = state.stream.as_ref().unwrap().current();
                let lease = current.borrow().clone().unwrap();
                assert_eq!(lease.ticket, ticket);
                assert_eq!(lease.file_id, id);
                let span = (args["startMs"].as_u64().unwrap(), args["endMs"].as_u64().unwrap());
                assert_eq!(span, (1150, 2800));
                write_clip(prepare(binary.clone(), &lease).unwrap(), &mut current, &output, span.0, span.1).await.unwrap();
                json!("browser.mp4")
            }
            command => panic!("unexpected browser request: {command}"),
        };
        input.write_all(format!("{value}\n").as_bytes()).await.unwrap();
    }
    assert!(node.wait().await.unwrap().success());
    verify_clip(&output, 1.65);
    if let Some(root) = std::env::var_os("GIGAAM_TEST_SCREENSHOTS") {
        fs::copy(&output, PathBuf::from(root).join("fixture/export-1150-2800.mp4")).unwrap();
    }
    assert!(state.stream.as_ref().unwrap().current().borrow().is_none());
    state.shutdown();
    transcript::remove("browser-video");
    transcript::remove("browser-audio");
    transcript::remove("browser-legacy");
}
