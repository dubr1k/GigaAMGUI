#!/usr/bin/env bash
# Linux x86_64. Сборка FFmpeg из проверенного архива, без программ и протоколов.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
mode=${1:-android}
base=${FF_BUILD_ROOT:-"$root/build/ffaudio"}/$mode
mkdir -p "$base"
cd "$base"
version=9.1
archive=ffmpeg-$version.tar.xz
if [[ ! -f $archive ]]; then
    curl -fLSs --retry 3 "https://ffmpeg.org/releases/$archive" -o "$archive.tmp"
    mv "$archive.tmp" "$archive"
fi
printf '%s  %s\n' 1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433 "$archive" | sha256sum -c -
if [[ ! -d ffmpeg-$version ]]; then tar -xf "$archive"; fi
cd "ffmpeg-$version"
case $mode in
    android)
        bin=${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin
        cc=$bin/aarch64-linux-android28-clang
        flags=(--target-os=android --arch=aarch64 --enable-cross-compile --cc="$cc" --ar="$bin/llvm-ar"
               --ranlib="$bin/llvm-ranlib" --nm="$bin/llvm-nm" --strip="$bin/llvm-strip" --host-cc=gcc)
        link=(-llog -Wl,-z,max-page-size=16384)
        out=${FF_OUT:-"$root/app/src/main/jniLibs/arm64-v8a"} ;;
    host)
        cc=gcc
        flags=(--disable-x86asm)
        link=(-I"${JAVA_HOME:?}/include" -I"$JAVA_HOME/include/linux" -lpthread)
        out=$base ;;
    *) exit 2 ;;
esac
if [[ ${FF_RELINK:-0} != 1 ]]; then
    ./configure "${flags[@]}" --disable-autodetect --disable-network --disable-programs --disable-doc \
        --disable-avdevice --disable-avfilter --disable-swscale --disable-debug --disable-everything \
        --enable-pic --enable-small --enable-static --disable-shared --disable-protocols \
        --enable-demuxer=mov,matroska,ogg,mp3,flac,wav,aac,ac3,eac3,asf,aiff,avi,amr,mpegts,mpegps,ape,wv,tta,caf,flv,mpc,mpc8 \
        --enable-decoder=aac,aac_latm,alac,mp3,mp3float,mp2,opus,vorbis,flac,ac3,eac3,dca,wmav1,wmav2,wmapro,wmalossless,amrnb,amrwb,ape,wavpack,tta,mpc7,mpc8,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_u8,pcm_f32le,pcm_f64le,pcm_mulaw,pcm_alaw,adpcm_ima_wav,adpcm_ms \
        --enable-parser=aac,aac_latm,ac3,mpegaudio,opus,vorbis,flac,dca
    make -j"${JOBS:-3}"
fi
mkdir -p "$out"
"$cc" -shared -fPIC -O2 -Wall -Werror -I. "$root/native/ffaudio.c" \
    -Wl,--exclude-libs,ALL -Wl,-soname,libffaudio.so -Wl,-z,defs \
    libavformat/libavformat.a libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a \
    -lm "${link[@]}" -o "$out/libffaudio.so"
