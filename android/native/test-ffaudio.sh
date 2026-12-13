#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
lib=${FF_BUILD_ROOT:-"$root/build/ffaudio"}/host
cd "$lib"
java=${JAVA_HOME:?}/bin/java
k=${GRADLE_HOME:?}/lib
stdlib=$(printf '%s' "$k"/kotlin-stdlib-[0-9]*jar)
src=$root/core/media/src/main/kotlin/dev/dubr1k/gigaam/core/media
"$java" -cp "$k/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$stdlib" \
    "$root/native/AudioSmoke.kt" "$root/app/src/main/kotlin/dev/dubr1k/gigaam/audio/FfAudio.kt" \
    "$src"/{AudioClip,Resampler,PcmSpool}.kt -d smoke.jar
run() {
    "$java" -Xcheck:jni -Xmx128m -Djava.library.path="$lib" -cp "smoke.jar:$stdlib" dev.dubr1k.gigaam.audio.AudioSmokeKt "$@"
}
ff() { ffmpeg -y -loglevel error "$@"; }
for ext in m4a mp3 flac wav ogg wma opus; do
    ff -f lavfi -i sine=frequency=440:sample_rate=44100:duration=2 -ac 2 "tone.$ext"
    run 0 2 < "tone.$ext"
done
ff -f lavfi -i sine=frequency=440:duration=2 -f lavfi -i sine=frequency=880:duration=2 -map 0:a -map 1:a -c:a flac multi.mka
run 1 2 440 < multi.mka
run 2 2 880 < multi.mka
run 3 -2 < multi.mka
run 0 -3 < tone.wav
printf 'invalid file' | run 0 -1
ff -f lavfi -i sine=duration=2 -f wav - | run 0 2
ff -f lavfi -i color=black:size=64x64:duration=2 -c:v mpeg4 silent.mp4
run 0 -2 < silent.mp4
ff -i silent.mp4 -i tone.m4a -map 0:v -map 1:a -c copy video.mp4
run 0 2 < video.mp4
# Unsupported default audio must not hide a second, decodable track.
ff -i tone.wav -i tone.wav -map 0:a -map 1:a -c:a:0 truehd -strict -2 -c:a:1 flac \
    -disposition:a:0 default -disposition:a:1 0 mixed.mka
run 0 2 < mixed.mka
run 1 -1 < mixed.mka
