# TinyASR and TinyLID distribution notice

## Licensing of the combined build

The original GigaAM GUI project files remain available under the MIT License
in the repository's `LICENSE`. The builds incorporating the TinyASR or
TinyLID libraries are distributed as a combined work under GNU GPL version 3.
The original copyright and license notices of the individual components
remain applicable. The GPL text is included in `TinyASR-GPL-3.0.txt`.

- TinyASR by [dkaraush and contributors](https://github.com/dkaraush/tinyasr), [Apache-2.0](TinyASR-Apache-2.0.txt).
- TinyLID by [dkaraush and contributors](https://github.com/dkaraush/tinylid), GPL-3.0.
- GigaAM model code is provided under its separate MIT notice.
- Silero VAD is distributed under its original MIT license, included in
  [Silero-VAD-MIT.txt](Silero-VAD-MIT.txt)
  ([upstream](https://github.com/snakers4/silero-vad/blob/446da2ad95fc90d67a3b12e12ea3f5410b9b3ec4/LICENSE)).
- TinyLID's upstream README describes a fine-tuned Whisper-tiny encoder.
  The original Whisper MIT notice is included in
  [Whisper-MIT.txt](Whisper-MIT.txt)
  ([upstream](https://github.com/openai/whisper/blob/86098128c0b4f24f0e2aa2994de830614b474227/LICENSE)).
- TinyASR's upstream README documents training-data attribution to
  [YODAS v3](https://huggingface.co/datasets/espnet/yodas3) (CC BY 3.0,
  see its dataset card for per-source attribution). The original
  upstream README and license are included in the corresponding source.
- Third-party components and model assets retain their respective licenses and
  notices.

## Exact corresponding source

The release package is built from the matching source revision of this
repository. The release source archive includes the application source and
build/installation scripts, alongside the pinned source of TinyASR and TinyLID
used by the distributed build.

| Component | Source revision |
| --- | --- |
| GigaAM GUI | The Git commit identified by the release tag |
| TinyASR | [c2e03f26442ab2e4b9e14c3919a85eede2f86d84](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84) |
| TinyLID | [3aa39d3ffd3fd25c15be35de1fbc8c2646fef238](https://github.com/dkaraush/tinylid/tree/3aa39d3ffd3fd25c15be35de1fbc8c2646fef238) |

The unchanged en-ru-uk and Silero files use the existing cache key
`8ca4715e57fce38e7e48a3fc2558776dd29b1d53`. Android embeds the TinyLID model
from the TinyASR revision above (see `android/native/build-tinyasr.sh`).
The desktop model files are checked against SHA-256 hashes
in `src/utils/tinyasr_assets.py`. The corresponding build scripts are
`packaging/tinyasr/`, the PyInstaller specs, the Rust Liquid Cargo manifest and
lockfile, and the CI workflow definitions. Model redistribution follows the
license and attribution in the upstream sources.

Obtain the release and its matching source from
https://github.com/dubr1k/GigaAMGUI/releases.
