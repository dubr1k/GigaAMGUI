#!/usr/bin/env bash
# Проверяем содержимое APK, а не каталог jniLibs. Linux x86_64, после assembleRelease.
set -euo pipefail
export LC_ALL=C
root=$(cd "$(dirname "$0")/.." && pwd)
release=${1:-$root/app/build/outputs/apk/release}
tools=${ANDROID_HOME:?}/build-tools/36.0.0
ndk=${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.3.13750724}
bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
abis=(arm64-v8a armeabi-v7a x86_64 x86)
declare -A machines=([arm64-v8a]=AArch64 [armeabi-v7a]=ARM [x86_64]='Advanced Micro Devices X86-64' [x86]='Intel 80386')
mkdir -p "$root/build"
tmp=$(mktemp -d "$root/build/check-apks.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
fail() { echo "${apk:-$release}: $*" >&2; exit 1; }

check_elf() {
    local entry=$1 so=$tmp/lib.so abi=${1#lib/} machine segments align symbols method
    abi=${abi%%/*}
    unzip -p "$apk" "$entry" > "$so"
    machine=$("$bin/llvm-readelf" -hW "$so" | awk '/Machine:/ {sub(/^.*Machine: +/, ""); print}')
    [[ $machine == "${machines[$abi]}" ]] || fail "$entry: $machine"
    segments=$("$bin/llvm-readelf" -lW "$so" | awk '$1 == "LOAD" {print $NF}')
    [[ -n $segments ]] || fail "$entry: no LOAD segments"
    for align in $segments; do
        (( align >= 16384 )) || fail "$entry: LOAD alignment $align"
    done
    symbols=$("$bin/llvm-nm" -D --defined-only "$so" | awk '{sub(/@.*/, "", $NF); print $NF}')
    case ${entry##*/} in
        libtinyasr_jni.so)
            for method in version lastError load setThreads fileNew fileNext fileProgress fileFree free; do
                grep -Fxq "Java_dev_dubr1k_gigaam_core_tinyasr_TinyAsrNative_$method" <<< "$symbols" || fail "$entry: $method"
            done ;;
        libffaudio.so) grep -Fxq Java_dev_dubr1k_gigaam_audio_FfAudio_decode <<< "$symbols" || fail "$entry: decode" ;;
        libonnxruntime.so) grep -Fxq OrtGetApiBase <<< "$symbols" || fail "$entry: OrtGetApiBase" ;;
        libonnxruntime4j_jni.so) grep -Fxq JNI_OnLoad <<< "$symbols" || fail "$entry: JNI_OnLoad" ;;
    esac
}

shopt -s nullglob
packages=("$release"/*.apk)
(( ${#packages[@]} == 5 )) || fail 'expected five APKs'
for variant in "${abis[@]}" universal; do
    apk=$release/app-$variant-release-unsigned.apk
    [[ -s $apk ]] || fail 'missing APK'
    unzip -tq "$apk"
    "$tools/zipalign" -c -P 16 4 "$apk"
    info=$("$tools/aapt2" dump badging "$apk")
    [[ $info == *"package: name='dev.dubr1k.gigaam' versionCode='3080000' versionName='3.8.0'"* ]] || fail 'package/version'
    [[ $info != *application-debuggable* ]] || fail 'debuggable'
    entries=$(unzip -Z1 "$apk")
    for file in classes.dex assets/ffaudio/NOTICE.txt assets/ffaudio/COPYING.LGPLv2.1 assets/TinyASR-GPL-3.0.txt; do
        grep -Fxq "$file" <<< "$entries" || fail "missing $file"
    done
    expected=("$variant")
    if [[ $variant == universal ]]; then expected=("${abis[@]}"); fi
    native=$(grep -E '^lib/[^/]+/[^/]+\.so$' <<< "$entries")
    diff -u <(printf '%s\n' "${expected[@]}" | sort) <(cut -d/ -f2 <<< "$native" | sort -u) || fail 'unexpected ABIs'
    for abi in "${expected[@]}"; do
        for name in tinyasr_jni ffaudio onnxruntime onnxruntime4j_jni; do
            grep -Fxq "lib/$abi/lib$name.so" <<< "$native" || fail "missing $abi/lib$name.so"
        done
    done
    while IFS= read -r entry; do check_elf "$entry"; done <<< "$native"
    sha256sum "$apk"
done
