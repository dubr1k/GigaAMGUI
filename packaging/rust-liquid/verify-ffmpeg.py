#!/usr/bin/env python3
"""Exercise the packaged decoder command on native CI hosts with small fixtures."""
import math
import pathlib
import struct
import subprocess
import sys
import tempfile

binary = pathlib.Path(sys.argv[1]).resolve(strict=True)
fixtures = pathlib.Path(sys.argv[2]).resolve(strict=True)
names = (
    "clip.wav", "clip.mp3", "clip.m4a", "clip.aac", "clip.mp4", "clip.mov",
    "clip.qta", "clip.3gp", "clip.avi", "clip.mkv", "clip.webm", "clip.ogg",
    "clip.opus", "clip.wma", "clip.flac", "video.mp4",
)
for name in names:
    result = subprocess.run(
        [str(binary), "-nostdin", "-hide_banner", "-nostats", "-loglevel", "error", "-xerror",
         "-copyts", "-start_at_zero", "-err_detect", "explode",
         "-protocol_whitelist", "file,pipe", "-i", str(fixtures / name),
         "-map", "0:a:0", "-vn", "-sn", "-dn",
         "-af", "aresample=16000:async=1:first_pts=0:min_hard_comp=0:min_comp=0",
         "-ac", "1", "-ar", "16000", "-c:a", "pcm_f32le", "-f", "f32le", "pipe:1"],
        stdin=subprocess.DEVNULL, capture_output=True,
        check=False, timeout=30,
    )
    if result.returncode or len(result.stdout) % 4:
        raise RuntimeError(f"{name}: decoder exit {result.returncode}: {result.stderr.decode(errors='replace')}")
    samples = [sample[0] for sample in struct.iter_unpack("<f", result.stdout)]
    if not 13_000 <= len(samples) <= 19_000 or not all(map(math.isfinite, samples)):
        raise RuntimeError(f"{name}: unexpected output length or non-finite sample")
    if not any(abs(sample) > 0.005 for sample in samples):
        raise RuntimeError(f"{name}: decoded audio is silent")
    print(f"{name}: {len(samples)} finite mono samples")


# Exercise the packaged video path too: a non-keyframe excerpt must be playable
# on its own and the audio-only MP4 fixture must not be identified as a movie.
def video_probe(path: pathlib.Path) -> bool:
    probe = subprocess.run(
        [str(binary), "-nostdin", "-v", "error", "-protocol_whitelist", "file,pipe",
         "-i", str(path), "-map", "0:V:0", "-c", "copy", "-frames:v", "1", "-f", "null", "-"],
        capture_output=True, timeout=15, check=False,
    )
    return probe.returncode == 0


if video_probe(fixtures / "clip.mp4") or not video_probe(fixtures / "video.mp4"):
    raise RuntimeError("Cannot distinguish an audio-only MP4 from video")
with tempfile.TemporaryDirectory() as temporary:
    clip = pathlib.Path(temporary) / "selection.mp4"
    subprocess.run(
        [str(binary), "-nostdin", "-v", "error", "-protocol_whitelist", "file,pipe",
         "-ss", "0.250", "-i", str(fixtures / "video.mp4"), "-t", "0.500",
         "-map", "0:V:0", "-map", "0:a:0", "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2",
         "-c:v", "mpeg4", "-q:v", "3", "-c:a", "aac", "-movflags", "+faststart", str(clip)],
        check=True, timeout=30,
    )
    audio = subprocess.check_output(
        [str(binary), "-nostdin", "-v", "error", "-i", str(clip), "-map", "0:a:0",
         "-ac", "1", "-ar", "16000", "-c:a", "pcm_f32le", "-f", "f32le", "pipe:1"],
        timeout=30,
    )
    if not video_probe(clip) or not 7500 <= len(audio) // 4 <= 8500 or not any(audio):
        raise RuntimeError("Selected clip must contain video and half a second of audio")
    print("MP4: video probe and 500 ms excerpt passed")
