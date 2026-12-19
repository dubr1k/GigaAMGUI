# GigaAM v3 Transcriber

[![Python 3.10+](https://img.shields.io/badge/Python-3.10%2B-blue)](https://www.python.org/)
[![Desktop: PyQt6](https://img.shields.io/badge/Desktop-PyQt6-41CD52)](https://www.riverbankcomputing.com/software/pyqt/)
[![API: FastAPI](https://img.shields.io/badge/API-FastAPI-009688)](https://fastapi.tiangolo.com/)
[![Web: Docker](https://img.shields.io/badge/Web-Docker-2496ED)](https://www.docker.com/)
[![GitHub stars](https://img.shields.io/github/stars/dubr1k/GigaAMGUI?style=social)](https://github.com/dubr1k/GigaAMGUI/stargazers)

[🇷🇺 Русская версия](README.md) · **🇺🇸 English**

Russian speech-to-text transcription for audio and video powered by **GigaAM-v3**. One shared service layer with five interfaces: Desktop GUI, CLI, REST API, Web GUI, and terminal TUI.

> GigaAM Transcriber is a complete workflow for transcription, export, diarization, and LLM post-processing—not just a model wrapper.

## Contents

- [Features](#features)
- [Quick start](#quick-start)
- [Updates and model downloads](#updates-and-model-downloads)
- [Live desktop](#live-desktop)
- [Interfaces](#interfaces)
- [Configuration](#configuration)
- [Intelligent audio preprocessing](#intelligent-audio-preprocessing)
- [ASR backend](#asr-backend)
- [Offline builds](#offline-builds)
- [Project layout](#project-layout)
- [Screenshots](#screenshots)
- [Credits](#credits)

## Features

- Batch processing, recursive folder scans, drag & drop, and media downloads through `yt-dlp`.
- Export to `txt`, `txt_timecodes`, `txt_diarize`, `txt_diarize_timecodes`, `md`, `srt`, and `vtt`.
- SRT/VTT are split into short phrases using punctuation and word timestamps;
  line count and line width are configurable without changing TXT/MD output.
- With diarization, SRT names a speaker only when the speaker changes
  (`Спикер №1:`), while VTT keeps a standard `<v Спикер №1>` voice span on every
  cue.
- Selectable diarization through `pyannote-community`, `pyannote-3.1`, ONNX PyAnnote + WeSpeaker, or NVIDIA Streaming Sortformer v2.1.
- Automatic quality diagnostics, conservative cleanup, and timeline-safe fallback.
- MLX RNN-T on Apple Silicon; CPU, CUDA, Intel XPU, and MPS support.
- LLM summaries, action items, and custom prompts.
- OpenAI-compatible API, Claude Code, Codex, OpenCode, Pi, oh-my-pi, and arbitrary CLI LLM providers. CLI tools are discovered automatically (PATH + homebrew/npm/bun/nvm); status and version are shown in the settings.
- RU/EN, light/dark themes, logs, stage-aware progress, and queue cancellation.
- Authenticated Web UI with SSE progress, restored tasks, and Docker hardening.

## Quick start

### 1. Install dependencies

```bash
git clone https://github.com/dubr1k/GigaAMGUI.git
cd GigaAMGUI
cp .env.example .env
python -m pip install -r requirements.txt
ffmpeg -version
```

### 2. Set a Hugging Face token for downloading Community-1

```env
HF_TOKEN=your_huggingface_token_here
```

Accept the terms for [`pyannote/speaker-diarization-community-1`](https://huggingface.co/pyannote/speaker-diarization-community-1). A local or already cached model does not require a token; ONNX and Sortformer do not require one.

Community-1 is the normal Python default and installs its runtime separately on first use. Existing `pyannote` settings and commands now select Community-1. Offline builds and Intel macOS retain ONNX by default; automatic Community-1 runtime installation is not supported on Intel macOS. Rust Liquid defaults to Community-1 on Windows and Linux and retains WeSpeaker on other platforms.
The Python version also offers `pyannote-3.1`, which requires a Hugging Face token, access to the model, and pyannote.audio 3.1 dependencies.

### Optional: live capture

```bash
# macOS 13+: ScreenCaptureKit for system audio, sounddevice for microphones
python -m pip install -r requirements-live-macos.txt

# Linux: sounddevice; system audio is available only from a PipeWire/PulseAudio monitor source
sudo apt install libportaudio2   # the Linux sounddevice wheel does not ship PortAudio
python -m pip install -r requirements-live-linux.txt
```

Portable and offline builds already bundle live capture (including PortAudio on
Linux); the commands above are only needed when running from source.

macOS requires **Microphone** permission for microphone capture and **Screen
Recording** permission for system audio. ScreenCaptureKit requires macOS 13 or
newer. Linux does not create a monitor source: enable PipeWire-Pulse or PulseAudio
and confirm an input device named `Monitor` is available. Missing dependencies,
permissions, or monitor sources report an error and do not create an audio track.

## Updates and model downloads

In Liquid, go to **Settings → Updates → Check for Updates**. In PyQt, use
**Help → Check for Updates**. Rust Liquid and Android include update controls
in Settings. Install the first build with these controls manually if your
current version predates them.

Application updates use [GitHub Releases](https://github.com/dubr1k/GigaAMGUI/releases)
only. The client verifies the signed catalog, selects the package for its
platform and checks its size and SHA-256. In Liquid and PyQt you can choose
manual checks, daily notifications, downloads with confirmation, or installation
on quit. Android requires system confirmation to install an APK.

In Liquid, open **Settings → Model Downloads**, choose the directory that
holds the weights and click **Download Model**. In PyQt, use **Settings →
Download Models**. Liquid, PyQt and the TUI share the selection for the current
user. If you already have a data root, select its `models` subdirectory.
Restart clients that were open when the path changed. Existing files stay in
their original directory. App updates leave model downloads under your control.

```bash
gigaam --check-update
gigaam --models
gigaam --model-dir "$HOME/GigaAM/models"
gigaam --download-model mlx:multilingual_v2_rnnt
```

MLX requires Apple Silicon. Run `gigaam --models` for the available IDs.
On Android, use the model screen to choose an app storage volume. The web
panel offers daily checks and manual model downloads. The host administrator
sets the Compose data directory and runs `python3 scripts/update_web.py --apply`
to install a verified server update.

## Check a transcript against the recording

Open a result, select the file and click a timed word to hear it. If only segment times are available, playback starts at the beginning of the segment. This works without subtitle or timestamped TXT export. A plain TXT file alone contains neither word times nor audio.

For a temporary URL import in Rust Liquid, enable **Keep audio until the result is closed** before processing to listen afterwards. By default, the app removes the temporary file after processing. You can still read and copy the text. Restarting the app does not restore in-memory transcripts or audio from history.

If processing takes longer than expected, expand the processing log below the progress bar. It distinguishes model download, verification, loading into memory and recognition. Copying the log includes stages and counters, not file names, paths or transcript text.

In the terminal, open a result with Enter. Use the arrow keys to select a word, Enter to play, Space to pause and Esc to close the reader. Playback requires a compatible local worker and an audio output device.

Live transcribes incoming audio. Showing intermediate text while processing an existing file does not use the microphone. To play back a Live session later, enable recording for the desired track before starting.

## Live desktop

The Desktop GUI's Live tab captures the microphone, system audio, or both sources
at once; each source has its own device selection. It can save `mic.wav` and
`system.wav` independently and, when both sources are captured, `mix.wav` as well.
After the session stops, it can export `txt`, `txt_timecodes`, `txt_diarize`,
`txt_diarize_timecodes`, `md`, `srt`, and `vtt`.

Diarization is selectable as off, anonymous live estimates, or after-stop
processing. Live estimates can change during the most recent 10 seconds; when
live diarization is unavailable, source labels are retained. After-stop mode adds
offline speaker labels to the recorded tracks.

The **Overlay** button opens a floating, always-on-top window with final and
partial transcript text. It accepts LLM questions using final events from the
current session as context and can cancel answer generation.

Live capture is supported on Windows, macOS, and Linux. On Windows, install
`requirements-live-windows.txt` (PyAudioWPatch). On macOS 13+, microphone capture
requires `requirements-live-macos.txt` and Microphone permission; system audio also
requires Screen Recording permission and ScreenCaptureKit. On Linux, install
`requirements-live-linux.txt` and the system `libportaudio2`; system audio is
available only through an existing PipeWire/PulseAudio monitor source, which the
application does not create. Released builds already bundle all of this.

### Optional: NVIDIA Sortformer

The full macOS `.app` already bundles Sortformer and NeMo. When running from
source, install Sortformer separately so the heavy NeMo stack does not inflate
the default installation:

```bash
python -m pip install -r requirements-sortformer.txt
python cli.py --diarize --diarization-backend sortformer -f audio.wav
```

This uses `nvidia/diar_streaming_sortformer_4spk-v2.1` with the official
high-latency model-card settings. The model auto-detects active
speakers, supports at most four voices, and does not require `HF_TOKEN`.
ASR-model-independent diarization was verified with `v3_e2e_rnnt`,
`multilingual_ctc` (220M), and `multilingual_large_ctc` (600M). Both CTC models
use the PyTorch backend.
CUDA is recommended; CPU is much slower. On Apple Silicon, Sortformer runs on
MPS. If a particular NeMo operation fails on MPS, the application retries once
on CPU and records the fallback reason in the processing log. The model
(~471 MB) is downloaded after the first **Start processing** click with
Sortformer selected and remains in the user cache. The Space's NeMo 2.5.3 pin
is intentionally avoided because later releases fix known vulnerabilities; the
optional requirements file pins the reviewed 2.7 branch.
For the Web UI, build the extended image with
`INSTALL_SORTFORMER=1 docker compose build gigaam-web`.

## Interfaces

| Interface | Start | Use case |
|---|---|---|
| Desktop GUI | `python app.py` | Regular interactive work |
| CLI | `python cli.py -f audio.wav -o output` | Scripts and automation |
| REST API | `python api.py` | Integrations, OpenAI Audio API compatible: [docs/API.md](docs/API.md) |
| MCP server | `gigaam mcp` | AI agents (Claude Code, Codex, Cursor): [docs/MCP.md](docs/MCP.md) |
| Web GUI | `docker compose up -d --build gigaam-web` | Local web panel at `http://127.0.0.1:8001/` |
| TUI *(preview)* | `cd tui && cargo run --release` | Interactive terminal queue |

### TUI

```bash
curl -fsSL https://raw.githubusercontent.com/dubr1k/GigaAMGUI/main/scripts/install_tui.sh | bash
gigaam
```

In the TUI, `/update` checks for a new release. From the shell, use
`gigaam --update` to install it or `gigaam --update-mode install` to opt in
to automatic installation at interactive startup. Run `gigaam --version`
for the TUI version and `gigaam --check-update` for the core version and
latest release. When a PyQt or Liquid install is present on the same
machine (`user_settings.json` found), settings — backend, model, LLM
provider, formats, diarization, and more — are shared between the TUI and
that app: whichever program saved last wins, and the other one picks up the
change on its next start.

**TUI 2.2.1.** The interface is Russian by default; `/lang ru|en` (the
«Language» row in Settings, or `--lang en` at start-up) switches it and stores
the choice in the `language` setting shared with the desktop app. Four tabs —
**Processing**, **LLM**, **Settings**, **Log** — are reached with F1–F4,
Tab/Shift+Tab or a click on the header. The Processing tab has the file queue
on the left and the parameter panel (engine, model, formats, diarization,
speakers, audio, folder) on the right: → moves the cursor into the panel, Enter
or a click opens the value menu. The «▶ Next:» line under the main area says
what to do next (paste a path → `s` starts → `L` runs the LLM → F9 saved files /
F2 answer); `?` opens the help with every key and command. The mouse is on: click
tabs, buttons, queue and settings rows, scroll lists with the wheel;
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
opens the selected item's path and details. The pet hides in narrow terminals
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
never automatically repeated. Reconnect waits for confirmed old-worker shutdown.
During ASR, Esc / Stop interrupts the current file (nothing is saved for it
and it is marked as interrupted) and stops the queue;
during LLM, Esc / Cancel request asks for cancellation. Another Esc / Terminate
now opens confirmation: Yes terminates the owned worker and descendants, while
No/Esc returns to waiting for cooperative cancellation. Unfinished output may
be lost; a remote API may continue processing on its server.
Large answers are not truncated as diagnostic logs: TUI accepts JSON messages up
to 8 MiB; exceeding that limit reports a connection error instead of waiting
forever. For ASR, the worker sends TUI only statuses and result paths; full
transcripts remain in the saved files.

**Progress and results.** Overall measures the whole batch, with the current
file's percentage below it; preparation without an estimate displays “—”. The
summary counts successful, failed, unstarted and interrupted files and elapsed
time. F9 / Results (also `r` when results exist) opens saved session files, even after
clearing the queue. Arrows select, PgUp/PgDn scroll the full path, Enter opens a
text result in the system viewer, O opens its folder, and Esc closes the picker.
Nothing opens automatically; missing files produce an error. The list currently
retains ASR outputs and the latest LLM run; earlier LLM-run history is not yet
implemented. Terminal restoration
is tested on macOS for normal exit, worker failure and panic unwinding; Windows
has compile-only verification so far.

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
run `gigaam --update`). The agent contract lives in `skills/gigaam/SKILL.md`;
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
worker; another Esc offers confirmed force-stop. Cue boundaries use word timestamps when available, with
deterministic timing inside the original ASR segment as the fallback. With diarization, SRT names a speaker only when the
speaker changes, and the width limit charges the label only to those cues — the
rest use the full configured width. VTT keeps a standard `<v Спикер №1>` voice
span on every cue: it is invisible in players but carries attribution and
styling. At extremely narrow widths the visible label is compacted while
preserving its identifying suffix; the VTT name is never truncated.

## Configuration

### Data and model directory

Set `GIGAAM_DATA_DIR` to place every large download on a drive of your choice.
The application creates `runtimes` plus dedicated `models/gigaam`,
`models/huggingface`, `models/onnx`, `models/torch`, `models/nemo`, and
`models/deepfilter` subdirectories. This covers the PyTorch runtime, GigaAM,
ONNX/MLX, Pyannote/Sortformer, NeMo, and DeepFilterNet.

- **Desktop GUI:** use `Settings → Data and model directory…`. Portable builds
  also offer this choice before the first download. Restart after changing it;
  existing models are deliberately not moved automatically.
- **GUI/CLI:** `python app.py --data-dir /mnt/large/GigaAMData` or
  `python cli.py --data-dir /mnt/large/GigaAMData ...`.
- **TUI:** `gigaam --data-dir /mnt/large/GigaAMData`.
- **REST API/Web:** set `GIGAAM_DATA_DIR` before server startup. With Docker
  Compose it is the selected **host** path:

```bash
GIGAAM_DATA_DIR=/mnt/large/GigaAMData docker compose up -d --build gigaam-web
```

Specialized variables (`HF_HOME`, `HUGGINGFACE_HUB_CACHE`, `TRANSFORMERS_CACHE`,
`TORCH_HOME`, `NEMO_HOME`, `ONNX_MODEL_DIR`, `GIGAAM_RUNTIME_DIR`, `GIGAAM_CONFIG_DIR`,
`GIGAAM_PYTORCH_MODEL_DIR`, and `GIGAAM_DEEPFILTER_DIR`) retain priority for
advanced layouts. On Windows, keep model/runtime paths free of Cyrillic
characters because some native DLL loaders cannot handle them reliably.

`ONNX_MODEL_DIR` is a root, not the folder of a single model: recognition, VAD
and the ONNX diarization models are downloaded into their own sub-folders
`<root>/<org>--<name>` (for example `istupakov--gigaam-v3-onnx`), and an empty
or partially downloaded sub-folder is completed. The old layout — one ASR
model folder with `config.json` inside — is still read; the other models then
come from the offline bundle or the Hugging Face cache.

Small user settings stay in the system config directory so changing disks does
not reset language, tokens, or processing preferences. Set `GIGAAM_CONFIG_DIR`
separately when a fully self-contained configuration is required.

For the Web UI, configure `.env`:

```env
WEB_SECRET=change_me
WEB_USERNAME=admin
WEB_PASSWORD=replace_with_strong_password
```

### Deploying the Web UI with Docker

```bash
cp .env.example .env
mkdir -p uploads results logs cache
docker compose up -d --build gigaam-web
curl -fsS http://127.0.0.1:8001/health
```

The container listens on **8000**; Compose publishes it on the host as
`127.0.0.1:8001`, so point your reverse proxy at 8001. The panel also serves the
MCP endpoint `/mcp` (Streamable HTTP); its key comes from `API_KEYS_FILE`
(`/data/.api_keys` under Compose, so it survives container recreation) and is
printed once on first start:

```bash
docker compose logs gigaam-web | grep -m1 'gam_'
```

This container does not serve `/v1/audio/transcriptions` — that is the separate
`api.py` service. The nginx snippet for `/mcp` (unbuffered SSE, long timeouts,
`client_max_body_size`) is `deploy/nginx-mcp-location.conf`.

Compose mounts the host-side `GIGAAM_DATA_DIR` at `/data` inside the container.
Do not put host absolute paths into `HF_HOME`, `TORCH_HOME`, `NEMO_HOME`,
`ONNX_MODEL_DIR`, or `GIGAAM_RUNTIME_DIR`: container caches must remain below
`/data`. The container root filesystem is read-only, so moving caches back under
`/home` will break VAD or diarization-model downloads.

When upgrading, rebuild the container but preserve `GIGAAM_DATA_DIR`, `uploads`,
`results`, and `logs`. Models and user files live in those mounts, and the new
container reuses them automatically; they do not need to be copied into a backup
of the container itself. If root created the bind-mount directories, grant UID
`1000` write access before starting the service. `src/` and `web/` are mounted
read-only, so new code reaches the container without a rebuild but new
dependencies do not: a container that restarts with `ModuleNotFoundError` after
an update needs `build`, not `restart`.

After an upgrade, check the health endpoint and logs in addition to container
status:

```bash
docker compose build gigaam-web && docker compose up -d gigaam-web
docker compose ps gigaam-web
docker compose logs --tail=200 gigaam-web
curl -fsS http://127.0.0.1:8001/health
```

Confirm that the GPU and the word-timestamp path are alive:

```bash
docker compose exec gigaam-web python -c "import torch; print(torch.cuda.is_available())"
docker compose exec gigaam-web python -c "from gigaam.model import GigaAMASR; print(hasattr(GigaAMASR, '_decode'))"
```

The second command must print `True`. Without `_decode` the ASR returns no word
timestamps, and speaker labels then collapse to a single speaker per recognition
block. The GigaAM revision is pinned in the `Dockerfile` and must match CI.

For diarization workloads, also confirm that the log contains neither `Read-only
file system` nor `VAD unavailable`, and that ASR segmentation uses VAD instead of
the emergency `overlap_chunks` fallback. You can retain a tag for the previous
image before upgrading for a quick rollback. Configure nginx or another reverse
proxy to the container at `127.0.0.1:8001` separately.

For RTX 50xx / Blackwell, install a compatible PyTorch build first:

```bash
python -m pip install torch==2.8.0 torchvision==0.23.0 torchaudio==2.8.0 --index-url https://download.pytorch.org/whl/cu128
python -m pip install -r requirements.txt
```

## Intelligent audio preprocessing

`AUDIO_PREPROCESSING_MODE=auto` is the default. The application measures
loudness, noise floor, estimated SNR, clipping, silence, DC offset, spectral
flatness, and low-frequency noise. It then selects pass-through, normalization,
light FFmpeg cleanup, or neural denoising. A second analysis rejects candidates
that increase clipping, erase speech, fail to improve measurable noise, or alter
duration. The enhanced track is used only for ASR; diarization keeps the aligned
canonical track and pauses are never removed.

For severe broadband noise, the official self-contained DeepFilterNet 0.5.6
binary is downloaded on demand, verified against a pinned SHA-256, and stored in
the runtime cache. No DeepFilterNet Python dependency is installed. Any download,
platform, or inference failure falls back to the canonical audio.

```env
AUDIO_PREPROCESSING_MODE=auto  # off | auto | light | denoise
# GIGAAM_DEEPFILTER_DIR=/writable/executable/cache
```

```bash
python cli.py --audio-preprocessing auto -f noisy.wav
```

## ASR backend

On macOS Apple Silicon, `auto` uses [gigaam-mlx](https://github.com/aystream/gigaam-mlx) when supported and falls back to PyTorch; on macOS Intel it uses ONNX, and on other platforms it keeps PyTorch as the validated default. The ONNX backend uses `onnx-asr==0.12.0` for older models and a separate ONNX Runtime adapter for the newer exports; no PyTorch is needed for ONNX.

`v4_rnnt` ([GigaAM-v4](https://huggingface.co/ai-sage/GigaAM-v4), Russian
and English) and `multilingual_v2_rnnt`
([GigaAM Multilingual v2](https://huggingface.co/ai-sage/GigaAM-Multilingual-v2),
21 languages) support PyTorch and ONNX. On Apple Silicon, `auto` prefers MLX
for v3 RNNT, v4 RNNT and Multilingual v2 RNNT. Offline, it uses an available
local ONNX model if MLX weights are missing.

For Multilingual v2, select `multilingual_v2_rnnt` and `mlx` in Liquid or run
`gigaam transcribe recording.wav --model multilingual_v2_rnnt --backend mlx`.
The first run downloads about 1.56 GB of [MLX weights](https://huggingface.co/aystream/GigaAM-Multilingual-v2-mlx).
Liquid and the TUI share these weights when configured with the same data
directory. The model detects the spoken language automatically. Use
`--backend onnx` to select ONNX explicitly.

The native Rust Windows/Linux interface uses separate ONNX exports.

Python ONNX uses third-party INT8 encoder exports
[guest363 v4](https://huggingface.co/guest363/gigaam-v4-e2e-rnnt-int8-onnx)
and [DonYin multilingual v2](https://huggingface.co/DonYin/gigaam-multilingual-v2-onnx).
Revisions and SHA-256 hashes are pinned; multilingual also downloads the pinned
tokenizer from the original ai-sage repository. The initial downloads are about
247 MB and 804 MB respectively. Offline use requires all corresponding files to
be cached beforehand; the standard offline archive does not include them. Both
exports are MIT licensed (`licenses/GigaAM-MIT.txt`). Only `int8` and the unset
value of `ONNX_QUANTIZATION` are supported for these exports. The v4 graph does
not expose word timings, so only segment boundaries are available; multilingual
provides token timings. Real-weight and frozen-bundle compatibility must still be
verified on each target platform.

The PyTorch path loads the original RNN-T weights with formatted `e2e` output:
486,276,070 bytes for v4 or 1,574,765,402 bytes for multilingual v2, plus about
5.4 MB of supporting files. These repositories contain executable Transformers
code; the application pins both code and weights to specific revisions.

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

Portable 1.3.1 builds align ONNX acceleration with the selected device:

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
python cli.py --backend mlx -f audio.wav
python cli.py --backend onnx --onnx-provider auto -f audio.wav
python cli.py --backend pytorch -f audio.wav
```

The same settings are available in the Desktop GUI and Web UI.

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

It preserves overlapping-speech powerset classes, extracts WeSpeaker embeddings, and performs constrained clustering. Native Windows always routes Sortformer through ONNX without NeMo. Linux/macOS use native NeMo when it is installed and otherwise select portable ONNX automatically. ONNX Sortformer uses CUDA→CPU on Windows/Linux and CoreML→CPU on macOS.

Run comparisons on a local licensed corpus:

```bash
python scripts/benchmark_asr_backends.py corpus/asr.json --backend onnx --backend pytorch --output asr-metrics.json
python scripts/benchmark_diarization_backends.py corpus/diarization.json --backend onnx --backend pyannote-community --output diarization-metrics.json
```

### TinyASR (RU / EN / UK, CPU)

The experimental `tinyasr-en-ru-uk` model supports Russian, English and Ukrainian
in file and Live recognition. Select a language explicitly or use automatic
recognition, which verifies the detected language with TinyLID. Manual selection
is faster for recordings in a known language. The compressed ASR, Silero VAD and
language identification models total about 37.4 MiB.

For Python clients built from source on Windows, macOS, or Linux, run
`python packaging/tinyasr/build.py` with a Rust toolchain. The released
applications already include the native engines.
Example: `gigaam transcribe meeting.wav --model tinyasr-en-ru-uk --language ru`.
REST and MCP use the `language` parameter. TinyASR and TinyLID use GPLv3. Combined builds are distributed under GPLv3;
the original project files retain their MIT notices. [Distribution terms and source](licenses/TinyASR-distribution.md).
[Upstream TinyASR](https://github.com/dkaraush/tinyasr) · [TinyLID](https://github.com/dkaraush/tinylid).

## Offline builds

Each release provides two variants:

- the standard build checks the selected ASR, preprocessing, and diarization
  chain after **Start processing**, logs every cache check/download/load and the
  selected device/provider, then downloads only missing artifacts;
- `*-offline.zip` includes the base ONNX ASR, VAD, and
  Pyannote+WeSpeaker diarization chain in a read-only `models` directory next to
  the executable. Selecting `GIGAAM_DATA_DIR` still keeps these bundled
  snapshots in use; it only places writable downloads and runtime data on the
  selected drive.

Sortformer, multilingual/MLX models, and gated pyannote models not present in
the offline bundle are downloaded to the writable user cache when selected and
network access is available. Pyannote still requires a valid read `HF_TOKEN`
and accepted terms for every gated repository. Preparation runs once before the
first file in a batch; a component-specific error stops the queue before
processing starts.

## Project layout

```text
GigaAMGUI/
├── app.py                 # PyQt desktop app
├── cli.py                 # scripting CLI
├── api.py                 # REST API
├── src/                   # core, services, GUI mixins, utilities
├── tui/                   # Ratatui frontend
├── web/                   # FastAPI Web UI
├── tests/
├── packaging/
├── assets/
├── Dockerfile
└── docker-compose.yml
```

## Screenshots

The Russian README carries the full gallery; the UI is bilingual (RU/EN toggle
in the header).

**GigaAM Liquid (native macOS app)**

| Processing | Settings → LLM: discovered CLI tools |
|---|---|
| ![Liquid — processing](assets/screenshots/liquid-processing-light.png) | ![Liquid — LLM tools](assets/screenshots/liquid-settings-llm-light.png) |

**Classic PyQt app (Windows / macOS / Linux)**

| Processing | LLM settings: tools table |
|---|---|
| ![PyQt — processing](assets/screenshots/pyqt-processing-light.png) | ![PyQt — LLM settings](assets/screenshots/pyqt-llm-settings-light.png) |

**Terminal UI (TUI, macOS / Linux)** — the interface is Russian by default (`/lang en`).

| Transcribing a batch of three files | LLM summary via Claude Code |
|---|---|
| ![TUI — processing](assets/screenshots/tui-processing.png) | ![TUI — LLM](assets/screenshots/tui-llm.png) |

| F9: saved results | Settings: detected LLM CLIs with versions |
|---|---|
| ![TUI — results](assets/screenshots/tui-results.png) | ![TUI — LLM provider picker](assets/screenshots/tui-settings-llm.png) |

### GigaAM Liquid

`GigaAMLiquid-macos-arm64-<version>.zip` is a native Swift/AppKit client with a
Liquid Glass look on macOS 26 (plain blur on 13–15). The archive holds a single
`GigaAMLiquid.app`; the frozen Python engine lives in `Contents/Resources` and
runs as a background worker, so no separate Python install is needed. Pages:
Processing, Result, Live (microphone and/or system audio via ScreenCaptureKit),
LLM with a provider status badge, API examples, Journal and Settings, where
Settings → LLM lists every CLI tool with status, version, path, Browse…, Check
and Rescan. The build is ad-hoc signed: open it via right-click → Open or run
`xattr -dr com.apple.quarantine /Applications/GigaAMLiquid.app`.

## Credits

- [SaluteDevices / GigaAM](https://github.com/salute-developers/GigaAM)
- [GigaAM-v3 on Hugging Face](https://huggingface.co/ai-sage/GigaAM-v3)
- [aystream / gigaam-mlx](https://github.com/aystream/gigaam-mlx)
- [NVIDIA Streaming Sortformer v2.1](https://huggingface.co/nvidia/diar_streaming_sortformer_4spk-v2.1)
- [DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) — MIT, optional neural noise suppression
- [oh-my-pi](https://github.com/can1357/oh-my-pi) — MIT, the colour palettes of the terminal UI (`tui/themes/`)
