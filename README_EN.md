<p align="center">
  <img src="assets/banner.png" alt="GigaAMGUI: from audio, video and Live recordings to a transcript, subtitles and a summary" width="100%">
</p>

# GigaAMGUI · GigaAM Transcriber

[![Python 3.10+](https://img.shields.io/badge/Python-3.10%2B-blue)](https://www.python.org/)
[![Desktop: PyQt6](https://img.shields.io/badge/Desktop-PyQt6-41CD52)](https://www.riverbankcomputing.com/software/pyqt/)
[![macOS: Swift](https://img.shields.io/badge/macOS-Liquid%20Glass-000000?logo=apple)](#gigaam-liquid--native-macos-app)
[![API: FastAPI](https://img.shields.io/badge/API-FastAPI-009688)](https://fastapi.tiangolo.com/)
[![Web: Docker](https://img.shields.io/badge/Web-Docker-2496ED)](https://www.docker.com/)
[![GitHub stars](https://img.shields.io/github/stars/dubr1k/GigaAMGUI?style=social)](https://github.com/dubr1k/GigaAMGUI/stargazers)

[🇷🇺 Русская версия](README.md) · **🇺🇸 English**

**[Download the latest version](https://github.com/dubr1k/GigaAMGUI/releases/latest)** · [Choose a build](#ready-builds) · [What's new in 4.0.2](docs/RELEASE_NOTES_4.0.2.md#english)

GigaAMGUI turns a recording of an interview, meeting or lecture into text. Open
an audio or video file, enable speaker separation and get a transcript with
each participant's turns. To check a name or number, click a word and listen to
the original phrase. Save the finished text as TXT or Markdown, and subtitles
as SRT or VTT.

**Where a recording is processed.** On a computer and on Android, recognition
runs locally. Downloading models for the first time needs a network connection.
With the web panel or API, the chosen server processes the recording. If you
send text to an external language model, its provider receives it.

| Task | Where to start |
|---|---|
| Transcribe a file on a computer | [GigaAM Liquid](#gigaam-liquid--native-macos-app) for Mac with Apple Silicon; [Rust Liquid or PyQt](#ready-builds) for Windows and Linux. A separate PyQt build exists for Intel Macs. |
| Record an interview on a phone | [Android 9 and newer](#android): download a model, enable transcription during recording and start the recorder. |
| Record a conversation on a computer | In [Live](#live-recording-and-real-time-transcription) choose the microphone, system audio or both. |
| Process a folder or connect another service | [TUI and CLI](#interfaces), [REST API](docs/API.md), [MCP](docs/MCP.md) or the [web panel in Docker](#web-panel-in-docker). |

This README describes `main`. Playback in the transcript editor requires
GigaAMGUI 3.3.1 or Android 3.8.1 or later. Check [Releases](https://github.com/dubr1k/GigaAMGUI/releases)
for the available builds.

## Contents

- [What it looks like](#what-it-looks-like)
- [Android](#android)
- [Check a transcript against the recording](#check-a-transcript-against-the-recording)
- [Features](#features)
- [Ready builds](#ready-builds)
- [Updates and model downloads](#updates-and-model-downloads)
- [Privacy and LLM](#privacy-and-llm)
- [GigaAM Liquid — native macOS app](#gigaam-liquid--native-macos-app)
- [Run from source](#run-from-source)
- [Interfaces](#interfaces)
- [Live: recording and real-time transcription](#live-recording-and-real-time-transcription)
- [LLM: summaries, action items and custom prompts](#llm-summaries-action-items-and-custom-prompts)
- [Subtitles](#subtitles)
- [Podcast or interview from separate tracks](#podcast-or-interview-from-separate-tracks)
- [Diarization — who speaks](#diarization--who-speaks)
- [Audio preprocessing and noise reduction](#audio-preprocessing-and-noise-reduction)
- [ASR backend](#asr-backend)
- [Where models and data are stored](#where-models-and-data-are-stored)
- [Offline builds](#offline-builds)
- [Web panel in Docker](#web-panel-in-docker)
- [Repository layout](#repository-layout)
- [License](#license)
- [Credits](#credits)

## What it looks like

### Liquid for macOS, Windows and Linux

| macOS · File processing | macOS · Live settings |
|---|---|
| ![GigaAM Liquid on Mac: files, model and output formats](assets/screenshots/liquid-processing-light-en.png) | ![GigaAM Liquid on Mac: microphone, system audio and session folder](assets/screenshots/liquid-live-dark-en.png) |

| Windows and Linux · Task extraction | Windows and Linux · System audio |
|---|---|
| ![Rust Liquid: source text and task extraction template](assets/screenshots/rust-liquid-llm-light.png) | ![Rust Liquid: Live audio source and model selectors](assets/screenshots/rust-liquid-live-dark.png) |

Rust Liquid shares the same interface on Windows and Linux. These screenshots show the Russian UI in Microsoft Edge and WebKit without the native window frame. [Choose a Windows installer or Linux AppImage](#ready-builds).

<details>
<summary>More GigaAM Liquid screenshots on Mac (Russian UI)</summary>

| Processing in dark mode | Live in light mode |
|---|---|
| ![Dark processing queue](assets/screenshots/liquid-processing-dark.png) | ![Live recording and transcript](assets/screenshots/liquid-live-light.png) |

| LLM templates | Provider and tool settings |
|---|---|
| ![Liquid — LLM](assets/screenshots/liquid-llm-light.png) | ![Liquid — LLM tools](assets/screenshots/liquid-settings-llm-light.png) |

Dark mode: [LLM](assets/screenshots/liquid-llm-dark.png) · [LLM settings](assets/screenshots/liquid-settings-llm-dark.png).

</details>

### Android

| Recorder | Transcript and player | Models |
|:---:|:---:|:---:|
| ![Android recorder](assets/screenshots/android-recording.png) | ![Transcript with playback controls](assets/screenshots/android-transcript.png) | ![Choosing a recognition model on Android](assets/screenshots/android-models.png) |

1. [Install the APK](android/RELEASE.md). In **Models**, download a recognition model — GigaAM v3 suits Russian speech. For speaker separation also download the speaker models.
2. Pick a saved file or enable **Transcribe while recording** before starting the recorder. In Live the text appears as the conversation goes and may change.
3. Tap a word in the transcript to hear it. To edit, tap the pencil, put the cursor on a word and choose **From cursor**. **Save** updates the text in the journal. The **Text size** setting changes the on-screen font, not the export.

[Android guide](android/README.md) · [How to fix a transcript](android/README.md#как-исправить-расшифровку) · [What to do if the sound is missing](android/README.md#как-прослушать-фразу)

### Classic app (PyQt, Windows / macOS / Linux)

| Processing | LLM |
|---|---|
| ![PyQt — processing](assets/screenshots/pyqt-processing-light.png) | ![PyQt — LLM](assets/screenshots/pyqt-llm-light.png) |

| LLM settings on Linux | Dark theme |
|---|---|
| ![PyQt — LLM settings](assets/screenshots/pyqt-llm-settings-light.png) | ![PyQt — dark theme](assets/screenshots/pyqt-processing-dark.png) |

### Terminal interface (TUI, macOS / Linux)

| Recognition: a batch of three files | Batch finished: summary and results |
|---|---|
| ![TUI — processing](assets/screenshots/tui-processing.png) | ![TUI — batch finished](assets/screenshots/tui-batch-done.png) |

| F9: saved results | F2: summary via Claude Code |
|---|---|
| ![TUI — results](assets/screenshots/tui-results.png) | ![TUI — LLM](assets/screenshots/tui-llm.png) |

| F3: detected LLM CLIs with versions | Help: keys and commands |
|---|---|
| ![TUI — LLM provider picker](assets/screenshots/tui-settings-llm.png) | ![TUI — help](assets/screenshots/tui-help.png) |

## Android

[GigaAM GUI](android/README.md) **4.0.2** recognizes speech right on the device.
The app (`dev.dubr1k.gigaam`) requires Android 9 or newer.
For most phones use `GigaAM-4.0.2-arm64-v8a.apk`; the separate `armeabi-v7a`,
`x86_64`, `x86` and universal APKs are listed in
[how to choose an APK and keep your data](android/RELEASE.md).

- Recognition runs locally with one of seven models including GigaAM v3 CTC, GigaAM v3 E2E
  RNN-T, GigaAM Multilingual CTC (21 languages), GigaAM v4 CTC and RNN-T, GigaAM
  Multilingual v2 RNN-T and TinyASR (75 languages, on-demand downloads).
- The recorder transcribes as it records; saved files can be transcribed with
  speaker separation. Results go to the on-device journal and export to `txt`,
  `txt_timecodes`, `txt_diarize`, `txt_diarize_timecodes`, `md`, `srt` and
  `vtt`.
- In **Models**, download, delete or resume a model, import audio and choose
  where weights are stored: the app's internal storage or a drive. Changing the
  folder leaves the old files on the drive, and you can return to them in the
  same menu. One folder is shared by recognition and speaker separation.
- In the editor, text is split into the original timed fragments: fix the text
  or the speaker name, remove a speaker label by clearing the field, **Reset**
  restores one fragment, and **Save** updates the journal without running
  recognition again. Edits stay only in app memory until saved.
- In **Settings → App updates**, check for updates and tap **Update**. If
  Android asks for permission, allow installs from GigaAM, return to the app
  and confirm in the system dialog. On older builds you may need to open the
  APK manually. Do not uninstall the existing app if installation fails.

Data and settings stay on the device; the network is needed only for the first
model download and for updates.

## Check a transcript against the recording

Open a result and select the file. Click a word with a timestamp to hear it in
the recording. If the model returned only the time of a turn, playback starts
at the beginning of the segment. No subtitle export or timestamped TXT is
needed for this. A plain TXT file alone contains no timing marks and does not
replace the original recording.

**Video and audio.** In Liquid for Mac, PyQt, Rust Liquid, Android and the web
app, choose **Audio only** to give the transcript more space. Choose **Video**
to see the current slide or screen recording. Switching does not restart or
resume playback, change the speed or discard your selection or edits. The
player remembers the last mode for videos and hides the switch for audio files.

**Find and save a clip.** Seek in the recording to find the corresponding
line in the transcript. Select a few words and play the selection. Playback
stops at the end of the selection. Use **MP4** to save the excerpt with sound
under a new name. If the transcript has segment timestamps only, the clip
includes the entire segments touched by the selection.

![Liquid on macOS: a selected phrase and its slide](assets/screenshots/liquid-result-video-light.png)

Playback requires access to the original recording and a supported codec.
An audio-only download from a URL has no picture. MP4 with H.264 video and
AAC audio works on most devices.

**In a browser**, open a task in **Results**. If the recording is unavailable,
choose **Open recording** and select the original file. Playback is local.
**Download MP4** asks for permission to send the **entire file** to the server.
The server exports up to 10 minutes without transcribing again and deletes
the temporary files after the transfer.

In the editor a click in the text places the cursor but does not start
playback. To listen to a spot, put the cursor on a word and start playback from
the cursor. Pause leaves the text open. If an edited word has no reliable
timing, playback starts at the beginning of the segment.

| Where you edit text | How to hear the phrase | Where edits go |
|---|---|---|
| GigaAM Liquid on macOS | In **Result** click the pencil. **⌘↩** plays from the cursor, **⇧⌘↩** pauses or resumes. | **⌘S** saves a separate TXT. |
| PyQt | After **Back to processing**, click **Result** on the **Processing** tab. In the editor, **F5** plays from the cursor, **F6** pauses. | A separate TXT. |
| Rust Liquid | Put the cursor on a word in the editor and start playback. | A separate TXT. |
| Android | Tap the pencil, touch a word and choose **From cursor**. | **Save** updates the journal entry. |
| Web | Click a word in reading mode. Use the pencil to edit. | **TXT** downloads a copy. Save it before closing the tab. |

For a temporary URL import in Rust Liquid, enable **Keep audio until the result
is closed** before processing to listen afterwards. By default, the app removes
the temporary file after processing. If the source is unavailable, the text can
still be read and copied. History after a restart does not restore the audio or
the text kept in the window's memory.

If processing takes longer than expected, expand **Processing log** below the
progress bar. It shows when model download, verification, loading into memory
and recognition started. **Copy log** copies stages and counters, not file
names, paths or transcript text.

In the terminal, open a result with Enter. The arrow keys select a word, Enter
plays it, Space pauses it and Esc closes the reader. Playback requires a
compatible local worker and an audio output device.

Live transcribes incoming audio. Showing intermediate text while processing a
finished file does not use the microphone. To check a Live session against the
sound afterwards, enable saving for the desired track before starting.

## Features

**Recognition**

- Batch processing of files and whole folders (including subfolders), drag &
  drop, and downloads from links through `yt-dlp`.
- Export to `txt`, `txt` with timecodes, `md`, `srt`, `vtt`, and with
  diarization to text with speaker names (with and without timecodes).
- GigaAM v3 models for Russian; GigaAM Multilingual and Multilingual v2 for
  multiple languages; the compact [TinyASR](#tinyasr-cpu) recognizes
  75 languages on the CPU.
- Python clients offer MLX on Apple Silicon, ONNX Runtime and PyTorch for
  GigaAM. [The backend choice](#asr-backend) depends on the model and hardware.
- Automatic audio preprocessing: the app evaluates the recording and, when it
  really helps, normalizes loudness, removes noise with a light filter or
  DeepFilterNet.

**Speakers and subtitles**

- In PyQt and the CLI, choose pyannote Community-1, pyannote 3.1, ONNX (pyannote
  + WeSpeaker) or NVIDIA Streaming Sortformer v2.1 for speaker separation.
- SRT/VTT are split into short phrases by punctuation and word timestamps; the
  line count and line width are configurable and do not affect TXT/MD.

**Real time**

- On Android the recorder recognizes speech from the microphone. On a computer
  system audio can be captured too. PyQt offers separate tracks, speaker
  separation and a floating overlay with text and assistant questions.

**LLM post-processing**

- Ready-made **Summary** and **Action items** modes plus a custom prompt.
- In the LLM API settings the **Timeout, s** field sets how long to wait for a
  reply or the next stream chunk; the default is 180 seconds. For a slow local
  server enter a larger integer and save the settings.
- Providers: any OpenAI-compatible or Anthropic API, as well as local CLIs —
  Claude Code, Codex, OpenCode, Pi, oh-my-pi and an arbitrary command.
- CLI tools are discovered automatically (including from homebrew, npm, bun and
  nvm, even when the app runs from Finder or Dock); their status and version
  are shown in the settings.

**Other**

- Russian and English interface, light and dark themes, event log, stage-aware
  progress, queue cancellation.
- [GigaAM Liquid](#gigaam-liquid--native-macos-app) and Rust Liquid: updates
  and model downloads, transcript editing with playback sync.
- On-device Android app: recorder, journal, editing and on-device updates.
- Authenticated web panel with SSE progress, restored tasks and a hardened
  Docker image.

## Ready builds

Download the file for your system from the
[Releases](https://github.com/dubr1k/GigaAMGUI/releases) page. The classic app
comes in two variants: **standard** downloads models on first launch, and
**offline** (`*-offline*`) contains the base ONNX models and needs neither
network nor a Hugging Face token — see [Offline builds](#offline-builds).

| System | Download |
|---|---|
| macOS, Apple Silicon — native app | `GigaAMLiquid-macos-arm64-<version>.zip` |
| macOS, Apple Silicon — classic PyQt | `GigaAMTranscriber-macos-app-<version>.zip` |
| macOS, Intel | `GigaAMTranscriber-macos-x86_64-app-offline-<version>.zip` (offline only, ONNX + CoreML, macOS 13+) |
| Windows x64 — Rust Liquid | `GigaAMGUI-Rust-Liquid-windows-x64-setup.exe` |
| Linux x64 — Rust Liquid | `GigaAMGUI-Rust-Liquid-linux-x64.AppImage` |
| Windows x64 — PyQt | `GigaAMTranscriber-windows-x64.exe` or `GigaAMTranscriber-windows-x64-offline.zip` |
| Linux x64 — PyQt | `GigaAMTranscriber-linux-x64` or `GigaAMTranscriber-linux-x64-offline.zip` |
| Android 9 and newer | `GigaAM-4.0.2-arm64-v8a.apk` for most phones, `GigaAM-4.0.2-universal.apk` if the architecture is unknown |

**Android.** Install one APK. The separate `armeabi-v7a`, `x86` and `x86_64`
variants take less space than the universal one. Download the models you need
in the app. If a preview version is already installed, export recordings and
transcripts first: data is not transferred automatically. See
[how to choose an APK and keep your data](android/RELEASE.md).

macOS builds are ad-hoc signed, so Gatekeeper may refuse the first launch. Open
the app via right-click → Open, or remove the quarantine attribute:

```bash
xattr -dr com.apple.quarantine /Applications/GigaAMLiquid.app
```

On Windows, Rust Liquid has an installer. PyQt runs without installation: for
the offline build unpack the ZIP first. Model paths must not contain Cyrillic
characters — some native libraries cannot handle them.

## Updates and model downloads

In Liquid, open **Settings → Updates → Check for Updates**. In PyQt, use
**Help → Check for Updates…**. In Rust Liquid and Android, open **App updates**
in Settings. Builds older than these commands need one manual install of the
new version.

Application updates come only from
[GitHub Releases](https://github.com/dubr1k/GigaAMGUI/releases). The client
verifies the signed catalogue, selects the package for its platform and checks
its size and SHA-256. If GitHub is unavailable, repeat the check later. In
Liquid and PyQt you can check manually, get notifications once a day, download
with install confirmation or install on quit. Android asks for system
confirmation before installing an APK. Update modes and server installation are
described in [docs/UPDATES.md](docs/UPDATES.md) (Russian).

To download a model in advance in Liquid, open **Settings → Model Downloads**.
In PyQt the entry is in **Settings → Download Models**. Click **Choose
folder…**, point to the directory that holds the weights, select a model and
click **Download model**. For a downloaded recognition model in Liquid click
**Use model**. Application updates do not update the weights.

On first launch after upgrading, Liquid for Mac shares its previous model
and backend selection with PyQt, the TUI and local `gigaam mcp`. Restart
open desktop and terminal clients. The stdio server reads the selection
on each request. MLX, ONNX and PyTorch use different weight formats.

Liquid, PyQt and the TUI of one user share one folder setting. To pick up
existing weights from `GIGAAM_DATA_DIR`, select its `models` subdirectory.
Restart clients that were open. Changing the folder leaves the old files in
place, so you can return to them.

```bash
gigaam --check-update
gigaam --models
gigaam --model-dir "$HOME/GigaAM/models"
gigaam --download-model mlx:multilingual_v2_rnnt
```

MLX requires an Apple Silicon Mac. `gigaam --models` shows the IDs for the
other engines. On Android choose **Models → Folder**. The web panel shows
**Updates and models**; the server folder is set by the administrator on the
host.

## Privacy and LLM

- **Recognition runs locally.** On the desktop and on Android, audio and video
  files are not uploaded anywhere. The network is used to download models and
  application updates, for `yt-dlp` media downloads and for the web panel, API
  or LLM provider you choose to use.
- **LLM post-processing is opt-in.** Only the transcript you send reaches the
  provider you select: an API endpoint you configure (OpenAI-compatible or
  Anthropic Messages API) or a local CLI tool (Claude Code, Codex, OpenCode, Pi,
  oh-my-pi or your own command). Local CLI providers run on your machine.
- **Safe CLI launch.** Agent CLIs run as an ordinary model request: without
  tools and without saving a session (`--no-tools --no-session` for pi/omp,
  `--tools "" --no-session-persistence` for Claude Code, `run --pure` for
  OpenCode). The **Allow agent tools and sessions** toggle lifts this
  restriction. The prompt is passed through stdin, not as a command-line
  argument, so long transcripts do not hit the argument limit.
- **Keys stay local.** Liquid stores the Hugging Face token and the API key in
  the macOS Keychain; other clients use their local settings or `.env`. The
  REST API and `/mcp` store only a hash of the access key in `.api_keys`
  (override the path with `API_KEYS_FILE`); the raw value is printed once on
  first start.

## GigaAM Liquid — native macOS app

**GigaAM Liquid** is a separate Swift/AppKit client with a Liquid Glass look
(macOS 26; macOS 13–15 use plain blur). The archive holds a single
`GigaAMLiquid.app`: all processing runs in the embedded Python engine in
`Contents/Resources`, launched as a background process. No separate Python
install is needed.

What the app has:

- **Processing** — drop files or paste a media link; output formats,
  diarization, speaker count and subtitle settings are on the same page.
- **Result** — open it from the sidebar or next to the processing log.
  Select a file and click a word in the transcript to hear the corresponding audio.
- **Live** — microphone and/or system audio (ScreenCaptureKit), track
  recording, transcription as you record, questions to the assistant about the
  current recording.
- **LLM** — summary, action items or a custom prompt for any transcript; the
  selected provider shows its status (`● 18.2.5`, `○ not found`).
- **Settings → LLM** — a table of all CLI tools with status, version and path;
  **Browse…**, **Check** and **Rescan** buttons; arguments and the inner
  provider for each CLI; the **Allow agent tools and sessions** toggle.
- **Journal**, **API** (REST server request examples), **Settings** (model,
  backend, diarization, audio, paths, theme, language).

Permissions: **Microphone** for voice recording, **Screen Recording** for
system audio (that is how ScreenCaptureKit works). The Hugging Face token and
the API key are stored in the Keychain.

Build it yourself:

```bash
# engine (PyInstaller, 5–20 minutes)
bash packaging/build_exe_mac.sh              # → dist/GigaAMTranscriber.app
# native client
swift build -c release --package-path macos/GigaAMLiquid
```

The exact bundle assembly (Info.plist, embedding the engine, signing) is
described in `.github/workflows/build.yml`, step «Assemble and verify app
bundle». For development, `swift run --package-path macos/GigaAMLiquid` from
the repository root is enough — the client finds the project's
`.venv/bin/python` by itself.

## Run from source

You need Python 3.10+ and `ffmpeg` in `PATH`.

```bash
git clone https://github.com/dubr1k/GigaAMGUI.git
cd GigaAMGUI
cp .env.example .env
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
python -m pip install -r requirements.txt
ffmpeg -version
python app.py
```

To download Community-1, accept the terms for
[`pyannote/speaker-diarization-community-1`](https://huggingface.co/pyannote/speaker-diarization-community-1)
and put a Hugging Face read token in `.env` (`HF_TOKEN=…`). A local snapshot or
an already cached model does not need a token. ONNX diarization and Sortformer
do not require one.

Additional requirement sets:

```bash
python -m pip install -r requirements-live-macos.txt     # Live on macOS 13+
python -m pip install -r requirements-live-windows.txt   # Live on Windows (PyAudioWPatch)
python -m pip install -r requirements-live-linux.txt     # Live on Linux (+ libportaudio2 pulseaudio-utils libasound2-plugins)
python -m pip install -r requirements-sortformer.txt     # NVIDIA Sortformer (pulls NeMo)
python -m pip install -r requirements-macos-mlx.txt      # MLX on Apple Silicon
```

For RTX 50xx (Blackwell) graphics cards install a compatible PyTorch first:

```bash
python -m pip install torch==2.8.0 torchvision==0.23.0 torchaudio==2.8.0 --index-url https://download.pytorch.org/whl/cu128
python -m pip install -r requirements.txt
```

## Interfaces

| Interface | Start | When it helps |
|---|---|---|
| Android | [Install APK](android/RELEASE.md) | Recorder and file transcription without a computer |
| GigaAM Liquid (macOS) | `GigaAMLiquid.app` | Everyday work on a Mac |
| Rust Liquid (Windows, Linux) | Windows installer or the Linux AppImage | File processing and transcript editing with playback |
| Classic GUI (PyQt) | `python app.py` | Windows, Linux, macOS |
| CLI | `python cli.py -f audio.wav -o output` | Scripts and batch automation |
| REST API | `python api.py` | Integrations, OpenAI Audio API compatible: [docs/API.md](docs/API.md) |
| MCP server | `gigaam mcp` | AI agents (Claude Code, Codex, Cursor): [docs/MCP.md](docs/MCP.md) |
| Web GUI | `docker compose up -d --build gigaam-web` | Local network server at `http://127.0.0.1:8001/` |
| TUI *(preview)* | `cd tui && cargo run --release` | Interactive terminal queue |

Install the TUI in one command:

```bash
curl -fsSL https://raw.githubusercontent.com/dubr1k/GigaAMGUI/main/scripts/install_tui.sh | bash
gigaam
```

In the interactive TUI, `/update` checks for a new release. From the shell, run
`gigaam --update` to install it; `gigaam --update-mode install` enables
automatic installation on a normal TUI start. `gigaam --version` shows the
client version, and `gigaam --check-update` shows the shared core version and
release status. If the TUI runs on a machine where a PyQt or Liquid client is
installed (`user_settings.json` found), settings — backend, model, LLM provider,
formats, diarization and more — are shared by the two programs. The TUI writes
only the settings you changed in it: edits made in the other program while the
TUI is open are not rolled back, and values this TUI build cannot use (such as
MLX on Linux) are not overwritten. The TUI picks up outside changes on its next
start.

**TUI 4.0.2.** The interface is Russian by default; `/lang ru|en` (the
«Language» row in Settings, or `--lang en` at start-up) switches it and stores
the choice in the `language` setting shared with the desktop app. Four tabs —
**Processing**, **LLM**, **Settings**, **Log** — are reached with F1–F4,
Tab/Shift+Tab or a click on the header. The Processing tab has the file queue
on the left and the parameter panel (engine, model, formats, diarization,
speakers, audio, folder) on the right: → moves the cursor into the panel, Enter
or a click opens the value menu. The «▶ Next:» line under the main area says
what to do next (paste a path → `s` starts → `L` runs the LLM → F9 saved files
/ F2 answer); `?` opens the help with every key and command. The mouse is on:
click tabs, buttons, queue and settings rows, scroll lists with the wheel;
`/mouse off` (or the «Mouse» row in Settings) hands the mouse back to the
terminal for text selection — or hold Shift (Linux/Windows) / Option (macOS).
`/settings` opens the Settings tab (a row list: Enter or a click changes the
value), not a separate menu.

**Queue and input.** Dropping or pasting files adds them to the queue without
Enter. Folders are scanned recursively in the background; unsupported entries
are skipped. A duplicate path selects the existing item without resetting its
result. Add / Insert / `/add` opens a labelled editor with arrows, Home/End,
Backspace/Delete and Ctrl+U; Esc closes it. Outside editing, Delete / × removes
one item, while Undo / Ctrl+Z / `/undo` restores the last removal. Full path
opens the selected item's path and details. Paths are read the same way
everywhere (input field, `/output`, `/llm-file`, headless): `My\ Dir` and
`"My Dir"` are one folder with a space, `~/…` is the home folder, `file://…` is
decoded completely. On Windows `\` is a path separator, not an escape.
`/output <folder>` creates the folder and is remembered between runs;
`/output -` returns to saving next to each file. `f` / F8 toggles SRT subtitles
without touching the other selected formats. The pet hides in narrow terminals
to leave room for the queue.

`s` / F5 starts pending files only. Enter on an item / Actions offers retrying
failed files (`/retry`) or processing the selected file (`/run-selected`);
reprocessing a completed item requires confirmation. Start locks immediately,
before worker acknowledgement. Clear / `/clear` cancels pending additions and
clears only the queue, preserving saved files and session results. Input errors
appear in the log; `/retry-input` retries the last failed block preserved when
new text was being edited or the worker disconnected. Letter shortcuts have
Russian aliases; F1–F12 are independent of the keyboard layout.

**Connection and stopping.** TUI checks worker compatibility and readiness at
startup without blocking the interface. After a disconnect, use Ctrl+R,
`/reconnect` or Reconnect: the queue and results stay, and the previous job is
never automatically repeated. Reconnect is allowed only after the old worker's
shutdown is confirmed; if shutdown is not confirmed (for example, a child still
holds the channel), Ctrl+R repeats the stop. Closing the terminal window
(SIGHUP) and `kill` (SIGTERM) end the TUI like a normal exit: the terminal is
restored, the worker and the CLIs it started are stopped. Adding files the
worker has not answered within 120 s is cancelled with a message and the input
is preserved. During ASR, Esc / Stop interrupts the current file (nothing is
saved for it and it is marked as interrupted) and stops the queue; during LLM,
Esc / Cancel request asks for cancellation. Another Esc / Terminate now opens
confirmation: Yes terminates the owned worker and descendants, while No/Esc
returns to waiting for cooperative cancellation. Unfinished output may be lost;
a remote API may continue processing on its server. Large answers are not
truncated as diagnostic logs: TUI accepts JSON messages up to 8 MiB; exceeding
that limit reports a connection error instead of waiting forever. For ASR, the
worker sends TUI statuses and result paths. Timestamps are used for playback in
the viewer. A folder with too many files for one response is added with a clear
"add in parts" error instead of dropping the connection; file names that are
not UTF-8 are shown as an error in the log. The protocol is always UTF-8,
including Windows paths with Cyrillic.

**Progress and results.** Overall measures the whole batch, with the current
file's percentage below it; preparation without an estimate displays “—”. The
summary counts successful, failed, unstarted and interrupted files and elapsed
time. F9 / Results (also `r`, when results exist) opens saved session files,
even after clearing the queue. Arrows select, PgUp/PgDn scroll the full path,
Enter opens a text result in the system viewer, O opens its folder, and Esc
closes the picker. Nothing opens automatically; missing files produce an error.
The list currently retains ASR outputs and the latest LLM run; earlier LLM-run
history is not yet implemented. Terminal restoration is tested on macOS for
normal exit, worker failure and panic unwinding (the panic text stays in the
normal terminal screen); Windows has compile-only verification so far.

**Colour themes.** `/theme` without an argument opens a scrollable list of
102 schemes, `/theme dark-monokai` switches by name (Tab completes it), the
«Theme» row in Settings opens the same list, and `--theme NAME` sets a scheme
for one run. The choice is stored in `tui_settings.json`. Bundled: `default`
(the previous colours), `mono` (terminal colours only, selection shown in
bold/reverse), our own `dark-hermes-pink`, and 99 palettes from
[oh-my-pi](https://github.com/can1357/oh-my-pi) (MIT; licence text in
`tui/themes/LICENSE-oh-my-pi`) — for example `dark-tokyo-night`,
`dark-gruvbox`, `light-github`, `light-solarized`. `light-*` schemes expect a
light terminal background, `dark-*` a dark one.

**Headless / for agents.** `gigaam transcribe FILE... [options]` and
`gigaam llm FILE... --mode summary [options]` run without the interactive UI:
one line per file on stdout, `--json` for a line-delimited stream of worker
events, exit codes `0`/`1`/`2`/`3` (`3` means the worker could not start —
run `gigaam --update`). Ctrl+C or SIGTERM stop the worker together with the
CLIs it started; if the worker crashes mid-run the command ends immediately
with code `3`. The agent contract lives in `skills/gigaam/SKILL.md`;
`gigaam --install-skill` installs it into `~/.claude/skills`,
`~/.codex/skills`, `~/.agents/skills`.

### Subtitle settings

Desktop GUI and Web UI expose subtitle controls next to the SRT/VTT formats.
The CLI accepts `--subtitle-sentence-split/--no-subtitle-sentence-split`,
`--subtitle-max-lines`, and `--subtitle-max-width`:

```bash
python cli.py -f audio.wav --format srt --format vtt \
  --subtitle-sentence-split --subtitle-max-lines 2 --subtitle-max-width 64
```

The TUI provides `/subtitle-split on|off`, `/subtitle-lines 1..4`, and
`/subtitle-width 20..100`; these values persist between runs. It also has
`/audio-mode auto|off|light|denoise`, `/llm-file <path>` (run the LLM on any
saved transcript), `/llm-path`, `/llm-provider-name`, `/llm-args`,
`/llm-tools on|off`; F2 opens the LLM answer tab and F9 opens saved files.
The first Esc during LLM work requests cancellation without terminating the
worker; another Esc offers confirmed force-stop. Cue boundaries use word
timestamps when available, with deterministic timing inside the original ASR
segment as the fallback. With diarization, SRT names a speaker only when the
speaker changes, and the width limit charges the label only to those cues — the
rest use the full configured width. VTT keeps a standard `<v Спикер №1>` voice
span on every cue: it is invisible in players but carries attribution and
styling. At extremely narrow widths the visible label is compacted while
preserving its identifying suffix; the VTT name is never truncated.

## Live: recording and real-time transcription

On [Android](#android) Live works with the microphone. Do not confuse it with
the **Show text on the fly** toggle: that one shows intermediate text while a
finished file is being processed.

In GigaAM Liquid and PyQt the sources are the microphone, system audio or both
at once, with a separate device selected for each. Optionally `mic.wav`,
`system.wav` and, with both sources, `mix.wav` are saved. After stopping, the
same export formats as for normal processing are available.

Diarization in Live has three modes: off, anonymous real-time estimates (labels
may change during the last 10 seconds) or full after-stop processing. The
**Overlay** button opens a floating window above other apps with final and
partial text; there you can also ask the LLM a question about what has already
been transcribed.

Platforms:

- **macOS 13+** — microphone through `sounddevice` (Microphone permission),
  system audio through ScreenCaptureKit (Screen Recording permission).
- **Windows** — `requirements-live-windows.txt` (PyAudioWPatch, WASAPI
  loopback).
- **Linux** — `requirements-live-linux.txt` plus the system `libportaudio2`,
  `pulseaudio-utils`, `libasound2-plugins`. System audio comes only from an
  existing PipeWire/PulseAudio monitor source: the app finds it through
  `pactl`, opens a stream on the ALSA `pulse` aggregate and switches to the
  selected monitor through `move-source-output`. If switching fails, the
  session ends with an error instead of recording the microphone in place of
  system audio.

Portable and offline builds already bundle everything for Live (including
PortAudio on Linux); the commands above are only needed when running from
source.

## LLM: summaries, action items and custom prompts

The LLM page accepts finished transcripts (files or pasted text) and runs them
through the selected model in one of three modes: **Summary**, **Action items**
or **Custom prompt**. The result is saved as `txt`, `md` or `docx` next to the
transcript or in the chosen folder.

### Providers

| Provider | How it works |
|---|---|
| **API** | Any OpenAI-compatible endpoint or the Anthropic Messages API. The type is detected from the URL. Retries on 429/5xx honour `Retry-After`. Google Gemini connects through `https://generativelanguage.googleapis.com/v1beta/openai/`. |
| **Claude Code** | `claude -p` — the local Anthropic CLI. |
| **Codex** | `codex exec` — the OpenAI CLI. The client picks the model. |
| **OpenCode** | `opencode run`, model as `provider/model`. |
| **Pi** | `pi -p`; an inner provider (anthropic, openai, google…) can be set. |
| **oh-my-pi** | `omp -p` — a fork of pi with 60+ providers; the model is given loosely (`opus`, `gpt-5.2`, `openai/gpt-5.2`). |
| **Other** | Your own command: the prompt is passed as the last argument and on stdin; write `{stdin}` in the arguments to pass it through stdin only. |

### How CLI tools are found

An app launched from Finder, Dock or a shortcut gets an "empty" system `PATH`
and does not see `claude`, `omp` or `codex` installed through homebrew, npm,
bun or nvm. The lookup therefore:

1. checks the process `PATH` and the usual install directories —
   `/opt/homebrew/bin`, `/usr/local/bin`, `~/.local/bin`, `~/.bun/bin`,
   `~/.npm-global/bin`, `~/.volta/bin`, `~/.cargo/bin`, all nvm versions, pnpm;
   on Windows — `%APPDATA%\npm`, scoop, bun, pnpm;
2. runs the found binary with `--version`; the settings show status (`●` found,
   `○` not found, `⚠` fails to start) and version;
3. gives the CLI the same extended `PATH`, so npm wrappers `claude`/`opencode`
   find `node`.

An empty path field means automatic lookup. **Browse…** selects a binary
manually, **Check** rechecks one tool, **Rescan** rechecks all of them. A tool
that is not found shows its install command.

### Safe launch

By default agent CLIs run as an ordinary model request: without tools and
without saving a session (`--no-tools --no-session` for pi/omp,
`--tools "" --no-session-persistence` for Claude Code, `run --pure` for
OpenCode). Summarizing a transcript is not a coding-agent task and should not
clutter its history. The **Allow agent tools and sessions** toggle removes this
restriction. The prompt is passed through stdin, not as a command-line
argument: long transcripts do not hit the argument limit (128 KiB on Linux).

**Arguments** in the settings are extra command-line flags appended as is, for
example `--thinking low`. Usually they are not needed. **Provider** for Pi and
oh-my-pi is the inner model supplier, to override the one configured in the
CLI itself.

## Subtitles

SRT/VTT settings sit next to the format selection: lines per block, maximum
line width and sentence splitting. They do not affect TXT and MD. The CLI
accepts the same options:

```bash
python cli.py -f audio.wav --format srt --format vtt \
  --subtitle-sentence-split --subtitle-max-lines 2 --subtitle-max-width 64
```

In the TUI — `/subtitle-split on|off`, `/subtitle-lines 1..4`,
`/subtitle-width 20..100`, and also `/audio-mode auto|off|light|denoise`,
`/llm-file <path>` (LLM on any saved transcript), `/llm-path`,
`/llm-provider-name`, `/llm-args`, `/llm-tools on|off`; F2 opens the LLM tab
with answers, F9 opens saved files. The first Esc during LLM work requests
cancellation without terminating the worker; another Esc offers confirmed
force-stop.

When word timestamps are available each cue gets exact boundaries; otherwise
time is distributed inside the original recognition segment. With diarization,
SRT labels a speaker only when the speaker changes (`Спикер №1:`), while VTT
adds a standard `<v Спикер №1>` to every cue — invisible in players but needed
for attribution and styling.

## Podcast or interview from separate tracks

The standard Liquid and Rust Liquid builds include podcast mode as of 4.0.2.

Add at least two synchronized recordings to the queue, one per participant.
Queue order determines speaker numbers.

- **Liquid (macOS)**: select **Podcast / interview** below the language setting on the processing page. For local files, leave the output folder blank to save next to the first track. If the first track came from a URL, select a permanent output folder.
- **Rust Liquid (Windows and Linux)**: select **Podcast / interview** above the file picker and choose an output folder.
- **PyQt**: select **Podcast / interview: one file per speaker** under diarization.

Choose the output formats and start processing. Both Liquid clients let you reopen the merged transcript from history without playing an individual track.

Export all tracks from the same starting point, including leading silence. The app
transcribes each track without diarization and orders turns by time, producing one
file per format, e.g. `podcast_diarize.txt` in Liquid or `podcast.gigaam.txt` in Rust Liquid. It does not mix audio.
For the CLI, use `--podcast` with multiple `-f` arguments, without `--diarize` or `--speakers`.

## Diarization — who speaks

| Engine | Features |
|---|---|
| **pyannote Community-1** | Default in the normal Python build, except Intel macOS; a separate environment is installed on first use. Downloading the model needs `HF_TOKEN` and access to the model; a local model works without a token. |
| **pyannote 3.1** | The previous engine in the Python version; needs `HF_TOKEN`, access to the model and pyannote.audio 3.1 dependencies. Selected as `pyannote-3.1`. |
| **ONNX** (PyAnnote + WeSpeaker) | No PyTorch and no token; preserves overlapping speech and clusters embeddings. Used in offline builds. |
| **NVIDIA Sortformer v2.1** | Detects the number of speakers itself (up to four); no token needed. Best on CUDA, on Apple Silicon it runs through MPS with automatic CPU fallback. The model (~470 MB) is downloaded on first use. |

The old `pyannote` value in settings and commands now selects Community-1.
Offline builds and Intel macOS keep ONNX by default. Automatic installation of
a separate Community-1 runtime is not available on Intel macOS; use ONNX or a
tested compatible Python through `GIGAAM_COMMUNITY_PYTHON`. Rust Liquid uses
Community-1 by default on Windows and Linux; on other platforms it keeps
WeSpeaker.

In Rust Liquid on Windows and Linux the WeSpeaker and segmentation models are
stored in `models/wespeaker` inside the app data directory. When the
recognition model changes, the program checks checksums and reuses already
downloaded files. Suitable files from old folders are copied into the shared
folder, originals stay in place.

On Windows automatic installation looks for a compatible Python through `py`
and `python` in `PATH`. If the managed Community-1 environment is incomplete,
the app installs a new one and keeps the old one. The
`GIGAAM_COMMUNITY_PYTHON` variable takes precedence: the user-specified
environment is not changed automatically, and on a dependency error the message
names the selected interpreter. Community-1 requires `pyannote.audio==4.0.7`, so
do not point at a Python with 3.1 installed. In `auto` mode check the actual
device in the log. Part of processing runs on the CPU even with CUDA. In the
child process the thread count does not exceed four by default for each of the
OpenMP, MKL and OpenBLAS pools. Explicit `OMP_NUM_THREADS`, `MKL_NUM_THREADS`
and `OPENBLAS_NUM_THREADS` values are not changed by the program.

Sortformer is already included in the full macOS build; from source install it
with `requirements-sortformer.txt` (NeMo 2.7 — the Space versions are
deliberately avoided because vulnerabilities were fixed later). On Windows
Sortformer runs through ONNX Runtime without NeMo. For the web panel build the
extended image: `INSTALL_SORTFORMER=1 docker compose build gigaam-web`.

```bash
python cli.py --diarize --diarization-backend sortformer -f audio.wav
python cli.py --backend onnx --diarize --diarization-backend onnx -f audio.wav
```

Diarization always gets the original track (without noise reduction), so
speaker timbre and timecodes are not distorted.

## Audio preprocessing and noise reduction

`AUDIO_PREPROCESSING_MODE=auto` (the default) measures loudness, noise floor,
estimated SNR, clipping, silence, DC offset and spectral features before
recognition and chooses one action: change nothing, normalize loudness, apply a
light FFmpeg filter or enable DeepFilterNet for severe broadband noise. The
processed variant is checked again and kept only if it is actually better —
without more clipping, lost speech or changed duration. Pauses are never
removed.

DeepFilterNet is the official Rust binary `0.5.6`, downloaded from GitHub
Releases on the first heavy noise case, verified by SHA-256 and stored in the
cache. No DeepFilterNet Python package is needed. Without network or on an
unsupported platform, recognition uses the original track.

```env
AUDIO_PREPROCESSING_MODE=auto   # off | auto | light | denoise
```

```bash
python cli.py --audio-preprocessing off -f studio.wav
```

## ASR backend

| Backend | Where and why |
|---|---|
| `auto` | MLX on Apple Silicon, ONNX on Intel macOS, PyTorch elsewhere. |
| `mlx` | [gigaam-mlx](https://github.com/aystream/gigaam-mlx) for Mac with Apple Silicon. |
| `onnx` | ONNX Runtime without PyTorch: older models through `onnx-asr`, newer ones through a separate adapter. Providers: CPU, CUDA, TensorRT, CoreML, DirectML. |
| `pytorch` | The classic engine; CPU, CUDA, Intel XPU, MPS. |

Choose **GigaAM v4 CTC** (`v4_ctc`) to compare results with RNN-T. The app downloads the [ONNX INT8 export](https://huggingface.co/guest363/gigaam-v4-e2e-ctc-int8-onnx) and verifies the model and vocabulary checksums. The download is about 242 MB. The model provides word timestamps. Transcription accuracy depends on the recording.

`v4_rnnt` ([GigaAM-v4](https://huggingface.co/ai-sage/GigaAM-v4), Russian and
English) and `multilingual_v2_rnnt`
([GigaAM Multilingual v2](https://huggingface.co/ai-sage/GigaAM-Multilingual-v2),
21 languages) are available through PyTorch and ONNX. On Apple Silicon `auto`
prefers MLX for v3 RNNT, v4 RNNT and Multilingual v2 RNNT. Offline, when MLX
weights are missing, it uses an available local ONNX model.

For Multilingual v2 select `multilingual_v2_rnnt` and the `mlx` engine in
Liquid. In the terminal run
`gigaam transcribe recording.wav --model multilingual_v2_rnnt --backend mlx`.
The first run downloads about 1.56 GB of [MLX weights](https://huggingface.co/aystream/GigaAM-Multilingual-v2-mlx).
Liquid and the TUI share them when the same data directory is selected. The
spoken language is detected automatically. For ONNX explicitly use
`--backend onnx`.

The native Rust interface on Windows/Linux uses separate ONNX exports.

Python ONNX uses third-party INT8 encoder exports
[guest363 v4](https://huggingface.co/guest363/gigaam-v4-e2e-rnnt-int8-onnx) and
[DonYin multilingual v2](https://huggingface.co/DonYin/gigaam-multilingual-v2-onnx).
Their revisions and SHA-256 hashes are pinned in the app; multilingual also
downloads the pinned tokenizer from the original ai-sage repository. The
initial downloads are about 247 MB and 804 MB. Offline use requires all files
of the needed model to be cached beforehand; the standard offline archive does
not include them. These exports are MIT licensed (`licenses/GigaAM-MIT.txt`).
Only `int8` and the unset value of `ONNX_QUANTIZATION` are supported for them.
The v4 RNN-T export exposes no word times: only segment boundaries are saved;
multilingual provides token times. Compatibility of real weights and frozen
builds should be verified on the target platform. Commands for checking real
models in an isolated temporary cache and through the built portable worker
are given below.

PyTorch loading uses the original RNN-T weights with formatted `e2e` output:
486,276,070 bytes for v4 or 1,574,765,402 bytes for multilingual v2, plus about
5.4 MB of supporting files. These repositories contain executable Transformers
code; the application pins both code and weight revisions.

**Real-model source and frozen smoke.** From the repository root, with the
Python runtime requirements and `pytest` installed, use a fresh temporary cache.
The first command downloads about 1.1 GB from public Hugging Face repositories;
no token is needed. The test is a short correctness smoke, not a WER benchmark.
It checks actual pinned files, CPU inference on `liquid_smoke.wav`, and v4
segment-only versus multilingual word timestamps:

```bash
set -e
unset HF_TOKEN HUGGING_FACE_HUB_TOKEN HUGGINGFACE_HUB_TOKEN HF_TOKEN_PATH
unset HF_HUB_OFFLINE TRANSFORMERS_OFFLINE HF_HUB_CACHE HUGGINGFACE_HUB_CACHE TRANSFORMERS_CACHE
export ASR_SMOKE_HOME="$(python -c 'import os,tempfile; print(tempfile.mkdtemp(prefix="gigaam-asr-", dir=os.getenv("RUNNER_TEMP") or None))')"
export GIGAAM_DATA_DIR="$ASR_SMOKE_HOME/data" GIGAAM_CONFIG_DIR="$ASR_SMOKE_HOME/config"
export HF_HOME="$ASR_SMOKE_HOME/hf" ONNX_MODEL_DIR="$ASR_SMOKE_HOME/onnx"
export HF_HUB_DISABLE_IMPLICIT_TOKEN=1 ASR_SEGMENTATION_MODE=fixed_chunks AUDIO_PREPROCESSING_MODE=off
python download_models.py --backend onnx --provider cpu --skip-vad \
  --model-dir "$ONNX_MODEL_DIR" --model v4_rnnt --model multilingual_v2_rnnt
export HF_HUB_OFFLINE=1
GIGAAM_TEST_REAL_ONNX=1 python -m pytest -q \
  tests/test_zapformer_onnx.py::test_real_pinned_model_on_speech_when_requested
```

For the actual PyInstaller portable application, run the same cached models
through its frozen JSONL worker, on each target OS/architecture. In the existing
GitHub Actions portable build matrix this can be a bash step immediately after
`Build (PyInstaller, portable spec)` with `BIN="${{ matrix.built }}"`:

```bash
# Keep the temporary environment and offline cache from the preceding block.
: "${BIN:?Set BIN to the built portable executable}"
for model in v4_rnnt multilingual_v2_rnnt; do
  python scripts/native_worker_smoke.py "$BIN" tests/fixtures/liquid_smoke.wav \
    "$ASR_SMOKE_HOME/frozen-$model" --backend onnx --model "$model"
done
```

The worker smoke requires a successful completion and non-empty transcript,
but does not measure accuracy. It uses provider `auto`; a CPU-only runner proves
CPU execution, not CUDA/CoreML compatibility. Check accelerated providers
separately on suitable hardware. Give this CI step an outer job timeout: the
worker helper's own timeout does not interrupt a blocked stdout read.

Portable builds align ONNX acceleration with the selected device:

- Windows/Linux ship one `onnxruntime-gpu` distribution. `auto` resolves
  `CUDAExecutionProvider → CPUExecutionProvider` and reuses CUDA/cuDNN from the
  selected hot-swappable PyTorch runtime (`cu124`/`cu128`), so ASR and
  Sortformer do not unexpectedly use different devices;
- macOS ships the regular `onnxruntime` and resolves
  `CoreMLExecutionProvider → CPUExecutionProvider`;
- DirectML and TensorRT remain explicit advanced choices and are accepted only
  when the installed ONNX Runtime exposes them.

Selecting CPU never downloads a CUDA runtime. An already selected and installed
CUDA runtime is activated before provider discovery, and the actual provider
chain is printed in the model-preparation log.

```bash
python cli.py --backend auto -f audio.wav
python cli.py --backend onnx --onnx-provider coreml -f audio.wav
```

### REST API (OpenAI-compatible)

`python api.py` serves the OpenAI Audio API contract: OpenAI SDK clients work
after changing `base_url` and the key (printed at first start). Backend,
provider and diarization are optional form fields (`asr_backend`,
`onnx_provider`, `diarize`, ...); `GET /v1/models` lists the accepted values and
the active configuration. A selection different from the server default gets an
isolated model loader for that request and does not reconfigure concurrent ones.

```bash
curl http://127.0.0.1:8000/v1/audio/transcriptions -H "Authorization: Bearer $GIGAAM_API_KEY" \
  -F "file=@audio.wav" -F "model=whisper-1" -F "response_format=srt" -F "asr_backend=onnx"
```

```python
from openai import OpenAI
client = OpenAI(base_url="http://127.0.0.1:8000/v1", api_key="gam_...")
print(client.audio.transcriptions.create(model="whisper-1", file=open("audio.wav", "rb")).text)
```

The key is stored as a hash in `.api_keys` (override the path with
`API_KEYS_FILE`); the raw value is printed once on first start — save it then.
`/mcp` uses the same key file.

Response formats, streaming, errors and extensions: [docs/API.md](docs/API.md) (Russian).

> `api.py` is its own process. `docker compose` starts the **web panel**
> (`gigaam-web`), which serves the UI and `/mcp` but **not** the `/v1/*` routes.
> If you need REST inside a container, run `api.py` alongside it (see below).

### MCP server for agents

The same engine is available to AI agents over the Model Context Protocol:
tools `transcribe` (url / path / base64 → text, segments, speakers, SRT/VTT),
`summarize` (summary, tasks, terms, custom prompt), `list_models`,
`list_llm_providers`, `server_status`; resources `gigaam://models`,
`gigaam://status`; prompts `meeting_notes`, `subtitles_review`.

```bash
claude mcp add gigaam -- gigaam mcp                       # local stdio (ships with the TUI install)
claude mcp add --transport http gigaam https://gigaam-site.dubr1k.space/mcp \
  --header "Authorization: Bearer gam_..."                # remote: /mcp in api.py and the web panel
```

Agent skills (`skills/gigaam`, `skills/gigaam-mcp`) are installed by
`gigaam --install-skill`. Clients, limits, errors and the nginx snippet:
[docs/MCP.md](docs/MCP.md) (Russian; the skills are English).
For local Claude Code, Codex, OMP, Pi, OpenCode and Hermes setup, including
the Python environment, skills and protocol checks, see the
[local harness guide](docs/LOCAL_HARNESSES.md) (Russian).

ONNX diarization is also available without PyTorch or an HF token:

```bash
python cli.py --backend onnx --diarize --diarization-backend onnx -f audio.wav
```

It preserves overlapping-speech powerset classes, extracts WeSpeaker
embeddings, and performs constrained clustering. Native Windows always routes
Sortformer through ONNX without NeMo. Linux/macOS use native NeMo when it is
installed and otherwise select portable ONNX automatically. ONNX Sortformer uses
CUDA→CPU on Windows/Linux and CoreML→CPU on macOS.

Run comparisons on a local licensed corpus:

```bash
python scripts/benchmark_asr_backends.py corpus/asr.json --backend onnx --backend pytorch --output asr-metrics.json
python scripts/benchmark_diarization_backends.py corpus/diarization.json --backend onnx --backend pyannote-community --output diarization-metrics.json
```

### macOS Intel

A separate offline asset is published for Intel Macs: the `.app` plus a
`models` folder. The build has no torch and no mlx — recognition, VAD and
diarization run entirely on ONNX Runtime (CoreML/CPU). macOS 13+ is required.
arm64 builds do not run on Intel: Rosetta works only the other way around.

To build from source, install Rust and OpenSSL 3 using Homebrew. Intel Macs
build `cryptography` locally. The packaged app needs neither build tool.

```bash
export OPENSSL_DIR="$(brew --prefix openssl@3)" OPENSSL_STATIC=1
python -m pip install -r requirements-macos-x86_64.txt -r requirements-live-macos.txt
bash packaging/build_exe_mac_x86_64.sh
```

### TinyASR (CPU)

[Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) supports 75 languages.
The model ID remains `tinyasr-en-ru-uk`. **Auto** detects Russian, English and Ukrainian.
For other languages, search by name or code (e.g. `Deutsch`, `de`). The 94 choices include
regional and writing variants. The first run downloads the selected pack and shared resources.
German and French share a pack. Run each required pack once before working offline.
In the TUI, type in the language menu to filter it.

For Python clients built from source on Windows, macOS or Linux, build the
native engines: `python packaging/tinyasr/build.py` (a Rust toolchain is
needed). Released builds already include the engines.
To prefetch a pack from source, run `python download_models.py --backend tinyasr --language de`.
For transcription use `gigaam transcribe meeting.wav --model tinyasr-en-ru-uk --language de`.
REST and MCP use the `language` parameter.
TinyASR uses Apache-2.0 and the standalone TinyLID uses GPLv3. Weights are pinned by SHA-256.
See [TinyASR](https://github.com/dkaraush/tinyasr) and
[TinyLID](https://github.com/dkaraush/tinylid).
Builds with these libraries are distributed under GPLv3. The original GigaAM
GUI source files remain under MIT. [Distribution terms and source](licenses/TinyASR-distribution.md).

## Where models and data are stored

All large downloads — the PyTorch runtime, GigaAM, ONNX/MLX, pyannote,
Sortformer, NeMo, DeepFilterNet — can be directed to a chosen drive with one
parameter, `GIGAAM_DATA_DIR`. It creates `runtimes` and
`models/{gigaam,huggingface,onnx,torch,nemo,deepfilter}` inside.

- **PyQt:** Settings → «Data and model directory…». The portable build offers to
  choose a folder before the first download. Restart after changing it; already
  downloaded models are not moved automatically.
- **Liquid:** the `GIGAAM_DATA_DIR` environment variable (for example through
  `launchctl setenv GIGAAM_DATA_DIR /Volumes/Data/GigaAM`); the embedded engine
  reads it the same way as the CLI.
- **CLI/GUI:** `python app.py --data-dir /mnt/large/GigaAMData`,
  `python cli.py --data-dir …`.
- **TUI:** `gigaam --data-dir …`.
- **REST API / Web:** set `GIGAAM_DATA_DIR` before starting the server.

In PyQt the «Hugging Face cache now» line shows where the program writes Hub
files in the current session. If it still points to the previous drive, check
`HF_HUB_CACHE`, `HUGGINGFACE_HUB_CACHE` and `HF_HOME` in the environment and
`.env`. Choose the folder again in Settings and answer «Yes» to the question
about separate paths. After a restart models, caches and runtimes use the
chosen drive. Answering «No» keeps the priority of separate paths. Previous
settings keep working as before. The program does not change system variables.

The `--data-dir` option in PyQt, CLI and TUI redirects downloads for one run.
A relative path in the TUI is resolved from the folder where the command was
started. It takes priority over `GIGAAM_DATA_DIR`, and `GIGAAM_DATA_DIR` over
the saved choice. Without forced switching, separate variables (`HF_HOME`,
`HF_HUB_CACHE`, `HUGGINGFACE_HUB_CACHE`, `TRANSFORMERS_CACHE`, `PYANNOTE_CACHE`,
`TORCH_HOME`, `NEMO_HOME`, `ONNX_MODEL_DIR`, `GIGAAM_RUNTIME_DIR`,
`GIGAAM_CONFIG_DIR`, `GIGAAM_PYTORCH_MODEL_DIR`, `GIGAAM_DEEPFILTER_DIR`) take
priority when one component has to live elsewhere. `ONNX_MODEL_DIR` is a root,
not a single-model folder: recognition, VAD and ONNX diarization models are
downloaded into their own subfolders `<root>/<org>--<name>` (for example
`istupakov--gigaam-v3-onnx`); an empty or incomplete subfolder is completed.
The old layout — one ASR model folder with `config.json` inside — is still
read; the other models then come from the offline bundle or the Hugging Face
cache. Small user settings (language, tokens, processing preferences) live in
the system config directory and survive a drive change.

## Offline builds

To work without a network, download a ZIP marked `offline`. It already contains
the base ONNX models for speech recognition, speech detection and speaker
diarization. They need neither a Hugging Face token nor PyTorch. Unpack the
archive completely. In the portable build do not separate the `models` folder
from the program. In GigaAM Liquid the models live inside the `.app`.

**The extended Liquid build for Apple Silicon** also includes the v4 and
Multilingual models. If you picked `full-offline`, download all parts of one
release into one folder, starting from `part000`, and the `partsha256` file.
Do not unpack the parts separately. Open a terminal in that folder and run:

```bash
shasum -a 256 -c GigaAMLiquid-macos-arm64-full-offline-*.tar.gz.partsha256 &&
  cat GigaAMLiquid-macos-arm64-full-offline-*.tar.gz.part[0-9][0-9][0-9] | tar -xzf -
```

If verification fails, download the damaged or missing part again. For models
not included in the chosen archive, download the weights in advance through
the settings. They go to the user cache, not inside the app.

Build a model set yourself:

```bash
python scripts/build_offline_models.py --output offline/models/hf
```

## Web panel in Docker

```bash
cp .env.example .env            # WEB_SECRET, WEB_USERNAME, WEB_PASSWORD
mkdir -p uploads results logs cache
docker compose up -d --build gigaam-web
curl -fsS http://127.0.0.1:8001/health
```

The container listens on **8000**; Compose publishes it on the host as
`127.0.0.1:8001` — point your reverse proxy at 8001. The panel also serves the
MCP endpoint `/mcp` (Streamable HTTP): its key comes from `API_KEYS_FILE`
(`/data/.api_keys` under Compose, so it survives container recreation) and is
printed once in the log on first start:

```bash
docker compose logs gigaam-web | grep -m1 'gam_'
```

This container has no `/v1/audio/transcriptions` routes — that is the separate
`api.py` service. The nginx snippet for `/mcp` (unbuffered SSE, long timeouts,
`client_max_body_size`) is `deploy/nginx-mcp-location.conf`.

`GIGAAM_DATA_DIR` for Compose is a **host** path; inside the container it is
mounted as `/data`. The container root filesystem is read-only, so caches
(`HF_HOME`, `TORCH_HOME`, `NEMO_HOME`, `ONNX_MODEL_DIR`, `GIGAAM_RUNTIME_DIR`)
must stay under `/data`.

When upgrading, rebuild the container but preserve `GIGAAM_DATA_DIR`,
`uploads`, `results` and `logs` — models and user files live in those volumes.
If the directories were created by root, grant UID `1000` write access. `src/`
and `web/` are mounted read-only, so new code reaches the container without a
rebuild but new dependencies do not: a container that fails after an update
with `ModuleNotFoundError` is fixed by `build`, not `restart`. After an update
check `/health` and the log:

```bash
docker compose build gigaam-web && docker compose up -d gigaam-web
docker compose ps gigaam-web
docker compose logs --tail=200 gigaam-web
```

The log must not contain `Read-only file system` or `VAD unavailable`. Check
that the GPU and diarization in the container are alive:

```bash
docker compose exec gigaam-web python -c "import torch; print(torch.cuda.is_available())"
docker compose exec gigaam-web python -c "from gigaam.model import GigaAMASR; print(hasattr(GigaAMASR, '_decode'))"
```

The second call must print `True`: without `_decode` ASR returns no word
timestamps, and speaker labeling then collapses to one speaker per recognition
block. The GigaAM revision is pinned in the `Dockerfile` and must match CI.

## Repository layout

```text
GigaAMGUI/
├── app.py                 # classic PyQt client
├── cli.py                 # command line
├── api.py                 # REST API (FastAPI)
├── src/
│   ├── core/              # recognition, diarization, subtitles
│   ├── services/          # shared layer: transcription, LLM, CLI registry (cli_tools.py)
│   ├── gui/               # PyQt mixins
│   ├── live/              # capture and live sessions
│   └── utils/             # ffmpeg, audio preprocessing, LLM HTTP client
├── macos/GigaAMLiquid/    # native Swift client for macOS
├── android/               # Android app in Kotlin and Jetpack Compose
├── desktop/               # Rust Liquid for Windows and Linux (Tauri)
├── tui/                   # Ratatui client
├── web/                   # web panel
├── packaging/             # PyInstaller specs and build scripts
├── tests/
└── docs/                  # CHANGELOG, release notes, guides
```

For developers: project rules are in [AGENTS.md](AGENTS.md); the list of
changes is in [docs/CHANGELOG.md](docs/CHANGELOG.md).

## License

GigaAMGUI is distributed under the MIT License — see [LICENSE](LICENSE).
Model authors and licenses are available in the apps and through
`gigaam --licenses`.

- Builds that include TinyASR or TinyLID are distributed as a combined work
  under GPLv3; the original GigaAMGUI files retain their MIT notices.
  [Distribution terms and source](licenses/TinyASR-distribution.md).
- GigaAM model code and the ONNX INT8 exports are MIT licensed
  (`licenses/GigaAM-MIT.txt`); Silero VAD is MIT (`licenses/Silero-VAD-MIT.txt`);
  pyannote Community-1 notices are in `licenses/pyannote-community-NOTICES.txt`.
- The TUI colour palettes from oh-my-pi are MIT
  (`tui/themes/LICENSE-oh-my-pi`).
- Third-party components and model assets retain their own licenses and
  notices; the texts shipped with the project are in `licenses/`.

## Credits

- [TinyASR](https://github.com/dkaraush/tinyasr) and
  [TinyLID](https://github.com/dkaraush/tinylid) — speech recognition and
  language identification
- [SaluteDevices / GigaAM](https://github.com/salute-developers/GigaAM) and
  [GigaAM-v3 on Hugging Face](https://huggingface.co/ai-sage/GigaAM-v3)
- [aystream / gigaam-mlx](https://github.com/aystream/gigaam-mlx) — MLX port
  for Apple Silicon
- [istupakov / onnx-asr](https://github.com/istupakov/onnx-asr) — lightweight
  cross-platform recognition on ONNX
- [NVIDIA Streaming Sortformer v2.1](https://huggingface.co/nvidia/diar_streaming_sortformer_4spk-v2.1)
  and the [Scrybl / ONNX export](https://huggingface.co/Scrybl/diar_streaming_sortformer_4spk-v2.1)
- [parakeet-rs](https://github.com/altunenes/parakeet-rs) — MIT, reference
  for streaming Sortformer on ONNX
- [DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) — MIT, neural
  noise suppression
- [oh-my-pi](https://github.com/can1357/oh-my-pi) — MIT, colour palettes of
  the terminal interface (`tui/themes/`)
