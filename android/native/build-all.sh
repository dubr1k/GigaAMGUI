#!/usr/bin/env bash
# Linux x86_64: две JNI-библиотеки для каждого ABI. Подпись здесь не нужна.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/27.3.13750724}
export JOBS=${JOBS:-2}
# Не добавляем цели в пользовательский Rust и не меняем его версию по умолчанию.
export RUSTUP_HOME=$PWD/build/rustup CARGO_HOME=$PWD/build/cargo RUSTUP_TOOLCHAIN=1.97.1
export RUSTUP_CONCURRENT_DOWNLOADS=2 RUSTUP_IO_THREADS=2
rustup toolchain install "$RUSTUP_TOOLCHAIN" --profile minimal --no-self-update \
    --target aarch64-linux-android,thumbv7neon-linux-androideabi,x86_64-linux-android,i686-linux-android
bash native/build-tinyasr.sh android
bash native/build-ffaudio.sh android
