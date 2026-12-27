# GigaAMLiquid for macOS

GigaAMLiquid is the native Swift/AppKit client for GigaAM Transcriber. Release
builds are self-contained: the headless Python worker (`GigaAMWorker.app`)
that performs model inference, media downloads and export is embedded inside
`GigaAMLiquid.app/Contents/Resources`, so the archive ships a single application.

## Requirements

- macOS 13 or newer on Apple Silicon.

## First launch from a release archive

Extract the archive and open the only application inside it:

```bash
open GigaAMLiquid.app
```

The app can be moved anywhere (Applications, Desktop, an external drive): the
companion runtime travels inside the bundle. Release archives contain no project
source tree and do not require a separately installed Python environment.
The regular archive downloads model files when they are first needed into the
user cache; the worker's working files (processing statistics) live in
`~/Library/Application Support/GigaAMLiquid`, never inside the bundle.

Community-1 uses its own isolated Python runtime. On first use it needs a
compatible CPython 3.10–3.13 on the machine, internet access, disk space, and
access to the gated Hugging Face model plus a read token. An existing local
model can be used without a token. Automatic Community-1 runtime installation
is not supported on Intel macOS; ONNX is the default there.

Running from a source checkout still works: when no embedded worker is found,
the client looks for `GigaAMWorker.app` beside itself and then for the project's
Python (`GIGAAM_PYTHON`, `.venv`, `python3`) with `python -m src.tui_worker`;
`GIGAAM_PROJECT_ROOT` overrides the search. The separate classic desktop app
continues to use PyQt; the Liquid worker does not bundle Qt.

## Offline release archive

The `GigaAMLiquid-macos-arm64-offline-*.zip` asset additionally embeds model
files under `GigaAMLiquid.app/Contents/Resources/models/hf`; no model downloads
are required and the worker runs with `HF_HUB_OFFLINE=1`.

Offline bundles default to ONNX diarization. Community-1 can only be selected
offline when its separate runtime and model are already available locally.

The release app is ad-hoc signed, not notarized. On first launch macOS may ask
for confirmation in Privacy & Security.

## Transcript playback

Select a file on the Result page and click a timed word in the transcript. When the recognizer supplies only segment times, playback starts at the segment boundary. Exporting plain TXT does not disable playback in the open result, but reopening the TXT alone cannot restore the original audio or word times. Keep the source file accessible. Selecting text in a technical export does not start playback.

For a video, switch between **Video** and **Audio only** without losing the current position, selection or edits. Drag the divider to resize the picture. On narrow windows the picture moves above the text. Open it in a separate window or double-click the picture for full screen. Press **Esc** to exit full screen. All views share the same playback clock.

Select text in the transcript and play the selection to stop at the end of the passage. Choose **MP4** to save a separate video clip with sound. The clip follows whole words or, if word timing is unavailable, whole utterances. For an unsupported container such as MKV, Liquid tries to keep the H.264 track in a temporary MP4. If the video cannot be played, you can still listen to the extracted audio.

Live transcribes incoming audio, unlike the progress display for an existing file. To listen after stopping Live, record the track you want to check. Without a saved track the transcript remains readable.

## Live capture and LLM

The Live page captures the microphone (AVAudioEngine) and, optionally, system
audio (ScreenCaptureKit) inside GigaAMLiquid itself and streams 16 kHz PCM to
the companion worker, which runs the same live pipeline as the PyQt client:
streaming recognition, optional diarization, exports and assistant questions.
macOS asks for Microphone access on the first recording and for Screen & System
Audio Recording when system audio is enabled; the companion never requests
permissions. The selected exports and any enabled 16 kHz recordings go to
the folder chosen on the Live page (`~/Documents/GigaAM/live` by default).

The Processing log opens at the beginning of the output, with the first line
fully visible; scroll within the log to inspect later messages.

The LLM page and Settings → LLM use the project's providers (an OpenAI-compatible
or Anthropic API, Claude Code, Codex, OpenCode, Pi, oh-my-pi or any other CLI). The API key
is stored in the Keychain.
