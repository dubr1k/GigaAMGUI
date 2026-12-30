#!/usr/bin/env bash
# Linux x86_64. TinyASR с многопоточным std и C-обёрткой JNI (Apache-2.0).
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
source "$root/native/targets.sh"
rev=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
work=${GIGAAM_NATIVE_WORK:-"$root/build/tinyasr"}
mkdir -p "$work"
cd "$work"
# Не скачиваем сотни мегабайт моделей. Сохраняем точные исходники для выпуска.
if [[ ! -d upstream.git ]]; then
    git init --quiet --bare upstream.git
    git -C upstream.git remote add origin https://github.com/dkaraush/tinyasr.git
fi
if ! git -C upstream.git cat-file -e "$rev^{commit}" 2>/dev/null; then
    git -C upstream.git fetch --quiet --depth=1 --filter=blob:none origin "$rev"
fi
# git archive скачал бы и веса при частичном клонировании. Ограничиваем restore.
src=$PWD/tinyasr-$rev
mkdir -p "$src"
files=(src include Cargo.toml LICENSE README.md)
git --git-dir=upstream.git --work-tree="$src" restore --source="$rev" --worktree -- "${files[@]}"
tar -czf tinyasr-source.tar.gz --sort=name --mtime=@0 --owner=0 --group=0 --mode='u=rwX,go=rX' \
    --transform="s,^,tinyasr-$rev/," -C "$src" "${files[@]}"
if [[ $mode == host ]]; then
    rust_target=x86_64-unknown-linux-gnu
    cc=gcc
    out=$PWD/host
    link=(-I"${JAVA_HOME:?}/include" -I"$JAVA_HOME/include/linux" -lpthread)
else
    # На Android pthread входит в libc, Rust std также использует dl и log.
    link=(-ldl -llog '-Wl,-z,max-page-size=16384')
fi
# Без сторонних крейтов. Не переносим флаги CPU хоста на устройства.
unset RUSTFLAGS CARGO_ENCODED_RUSTFLAGS
cargo build --offline --release --lib --features c-api --target "$rust_target" \
    --manifest-path "$src/Cargo.toml" --target-dir "$PWD/target" -j "${JOBS:-2}"
mkdir -p "$out"
# API 10 требует один язык. Встраиваем проверенный TinyLID в JNI, чтобы
# режим «Авто» работал и со старыми офлайн-комплектами из двух файлов.
git --git-dir=upstream.git show "$rev:models/tinylid.bin.gz" | gzip -dc > tinylid.bin
echo 'fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc  tinylid.bin' | sha256sum -c -
cat > tinylid.S <<'ASM'
.section .rodata
.balign 16
.global lid_start, lid_end
.hidden lid_start, lid_end
lid_start:
.incbin "tinylid.bin"
lid_end:
.section .note.GNU-stack,"",%progbits
ASM
# C-слой не вносит второй аллокатор Rust. Неразрешённые символы — ошибка сборки.
"$cc" -shared -fPIC -O2 -Wall -Werror -I"$src/include" \
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,defs -Wl,-soname,libtinyasr_jni.so \
    tinylid.S "$root/native/tinyasr-jni/src/tinyasr_jni.c" "target/$rust_target/release/libtinyasr.a" \
    -lm "${link[@]}" -o "$out/libtinyasr_jni.so"
echo "==> $out/libtinyasr_jni.so"

# Только для тестов на Linux. Веса не кладём в дерево исходников или в APK.
if [[ $mode == host && ${TINYASR_TEST_MODELS:-0} == 1 ]]; then
    for model in en-ru-uk.tzf silero_vad.onnx; do
        git --git-dir=upstream.git show "$rev:models/$model.gz" | gzip -dc > "$out/$model"
    done
    cd "$out"
    printf '%s  %s\n' \
        78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69 en-ru-uk.tzf \
        f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31 silero_vad.onnx | sha256sum -c -
fi
