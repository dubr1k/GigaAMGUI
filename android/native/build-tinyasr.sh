#!/usr/bin/env bash
# Собрать JNI-библиотеку TinyASR под Android (arm64) и под хост (для тестов).
#
# Распознаватель (dkaraush/tinyasr, GPLv3) не лежит в этом репозитории:
# скрипт забирает закреплённую ревизию, собирает статическую библиотеку с
# C-API и линкует её с тонкой C-обёрткой src/tinyasr_jni.c.
#
# Почему C, а не Rust: статическая библиотека приносит свой std, и cdylib на
# Rust падает на дублирующихся __rust_alloc. C-слой своего std не имеет.
#
# Требуется: rustup target add aarch64-linux-android, Android NDK 27+.
set -euo pipefail

REV="8ca4715e57fce38e7e48a3fc2558776dd29b1d53"
HERE="$(cd "$(dirname "$0")" && pwd)"
WRAPPER="$HERE/tinyasr-jni"
APP_LIBS="$(cd "$HERE/.." && pwd)/app/src/main/jniLibs/arm64-v8a"
WORK="${GIGAAM_NATIVE_WORK:-$HERE/.work}"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-/opt/toolchains/android-sdk}/ndk/27.3.13750724}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=28

mkdir -p "$WORK" "$WRAPPER/libs" "$WRAPPER/include" "$APP_LIBS"

if [ ! -d "$WORK/tinyasr/.git" ]; then
    git clone --quiet https://github.com/dkaraush/tinyasr.git "$WORK/tinyasr"
fi
git -C "$WORK/tinyasr" checkout --quiet "$REV"
cp "$WORK/tinyasr/include/tinyasr.h" "$WRAPPER/include/tinyasr.h"

# Сборка со std: она даёт многопоточность (tinyasr_set_threads реально
# запускает потоки). С C-слоем дублей __rust_alloc не возникает — они были
# только при линковке cdylib на Rust, у которого свой std.
build_static() {
    local target="$1"
    echo "==> tinyasr под $target"
    ( cd "$WORK/tinyasr" && cargo build --release --target "$target" --features c-api )
    cp "$WORK/tinyasr/target/$target/release/libtinyasr.a" "$WRAPPER/libs/libtinyasr-$target.a"
}

# $4 — дополнительные каталоги с заголовками: для хоста это JDK, у NDK jni.h уже внутри.
link_so() {
    local target="$1" compiler="$2" output="$3" extra="${4:-}" libs="${5:--lm}"
    echo "==> $output"
    "$compiler" -shared -fPIC -O2 -Wl,--gc-sections -Wl,-z,max-page-size=16384 \
        -I "$WRAPPER/include" $extra -o "$output" "$WRAPPER/src/tinyasr_jni.c" \
        "$WRAPPER/libs/libtinyasr-$target.a" $libs
}

build_static aarch64-linux-android
# На Android pthread входит в libc: отдельная -lpthread там не существует.
link_so aarch64-linux-android "$TC/bin/aarch64-linux-android${API}-clang" \
    "$APP_LIBS/libtinyasr_jni.so" "" "-lm"

build_static x86_64-unknown-linux-gnu
# На хосте jni.h берётся из JDK: у NDK он свой и с системным gcc не совместим.
JDK="${JAVA_HOME:-/opt/toolchains/jdk-21}"
link_so x86_64-unknown-linux-gnu gcc "$WRAPPER/libs/libtinyasr_jni-x86_64.so" \
    "-I$JDK/include -I$JDK/include/linux" "-lm -lpthread"

echo "готово:"
ls -lh "$APP_LIBS/libtinyasr_jni.so" "$WRAPPER/libs/libtinyasr_jni-x86_64.so"
echo
echo "Для тестов на хосте:"
echo "  GIGAAM_TINYASR_LIB=$WRAPPER/libs/libtinyasr_jni-x86_64.so"