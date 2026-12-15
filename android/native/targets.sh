# shellcheck shell=bash disable=SC2034
# Общая таблица для обеих JNI-библиотек. Выполнять через source из build-*.sh.
abis=(arm64-v8a armeabi-v7a x86_64 x86)
mode=${1:-android}
case $mode in
    android)
        for abi in "${abis[@]}"; do bash "$0" "$abi"; done
        exit 0 ;;
    host) return 0 ;;
    arm64-v8a) rust_target=aarch64-linux-android; arch=aarch64 ;;
    # В kernels.rs TinyASR использует инструкции NEON даже при сборке со std.
    armeabi-v7a) rust_target=thumbv7neon-linux-androideabi; arch=arm ;;
    x86_64) rust_target=x86_64-linux-android; arch=x86_64 ;;
    x86) rust_target=i686-linux-android; arch=x86 ;;
    *) echo "Usage: $0 [android|host|${abis[*]}]" >&2; exit 2 ;;
esac
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/27.3.13750724}
bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
# В NDK префикс ARMv7 отличается от имени цели Rust.
cc=$bin/${rust_target/thumbv7neon-/armv7a-}28-clang
[[ -x $cc ]] || { echo "Missing NDK compiler: $cc" >&2; exit 1; }
out=${root:?}/app/src/main/jniLibs/$mode
