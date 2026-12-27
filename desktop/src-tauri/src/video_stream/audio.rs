//! A decoder fallback for containers the system webview cannot play. Expose a
//! seekable, virtual 16 kHz mono WAV; never materialize the whole recording in
//! RAM or on disk. A seek restarts FFmpeg at the requested millisecond.

use super::Lease;
use std::io;
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::atomic::AtomicBool;
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::process::Command;

const BYTES_PER_MS: u64 = 16 * 4;

pub(super) fn header(duration_ms: u64) -> io::Result<(Vec<u8>, u64)> {
    let bytes = duration_ms.checked_mul(BYTES_PER_MS).filter(|n| *n <= u64::MAX - 80)
        .ok_or(io::ErrorKind::InvalidData)?;
    let mut wav = Vec::with_capacity(80);
    // RF64 uses a ds64 chunk for recordings above the RIFF size limit.
    let length = if bytes + 36 > u32::MAX as u64 {
        wav.extend_from_slice(b"RF64\xff\xff\xff\xffWAVEds64\x1c\0\0\0");
        wav.extend_from_slice(&(bytes + 72).to_le_bytes());
        wav.extend_from_slice(&bytes.to_le_bytes());
        wav.extend_from_slice(&(bytes / 4).to_le_bytes());
        wav.extend_from_slice(&[0; 4]);
        u32::MAX
    } else {
        wav.extend_from_slice(b"RIFF");
        wav.extend_from_slice(&((bytes + 36) as u32).to_le_bytes());
        wav.extend_from_slice(b"WAVE");
        bytes as u32
    };
    // WAVE_FORMAT_IEEE_FLOAT, 1 channel, 16kHz, 64000 bytes/s, 4B samples.
    wav.extend_from_slice(b"fmt \x10\0\0\0\x03\0\x01\0\x80\x3e\0\0\0\xfa\0\0\x04\0\x20\0data");
    wav.extend_from_slice(&length.to_le_bytes());
    let size = wav.len() as u64 + bytes;
    Ok((wav, size))
}

pub(super) async fn write(
    mut socket: TcpStream, lease: Arc<Lease>, path: PathBuf, header: &[u8], start: u64, length: u64,
) -> io::Result<()> {
    let offset = header.len() as u64;
    let end = start + length;
    if start < offset {
        socket.write_all(&header[start as usize..end.min(offset) as usize]).await?;
        if end <= offset { return Ok(()); }
    }
    let position = start.saturating_sub(offset);
    let remaining = end - offset - position;
    let command = tokio::task::spawn_blocking(move || {
        let (binary, digest) = lease.decoder.get().ok_or(io::ErrorKind::PermissionDenied)?;
        crate::bundled_ffmpeg::verified_command(binary, digest, &AtomicBool::new(false)).map_err(io::Error::other)
    }).await??;
    let mut decoder = Command::from(command)
        .args(["-nostdin", "-hide_banner", "-loglevel", "error", "-protocol_whitelist", "file,pipe", "-threads", "2", "-ss"])
        .arg(format!("{}ms", position / BYTES_PER_MS)).arg("-i").arg(path)
        .args(["-map", "0:a:0", "-vn", "-sn", "-dn", "-af", "aresample=16000:async=1:first_pts=0:min_hard_comp=0:min_comp=0"])
        .args(["-ac", "1", "-ar", "16000", "-c:a", "pcm_f32le", "-f", "f32le", "pipe:1"])
        .stdin(Stdio::null()).stderr(Stdio::null()).stdout(Stdio::piped()).kill_on_drop(true).spawn()?;
    let mut pcm = decoder.stdout.take().expect("piped audio");
    let mut skip = [0; BYTES_PER_MS as usize];
    pcm.read_exact(&mut skip[..(position % BYTES_PER_MS) as usize]).await?;
    let count = tokio::io::copy(&mut pcm.take(remaining), &mut socket).await?;
    if count == remaining {
        // A bounded range may finish before the decoder reaches EOF.
        let _ = decoder.kill().await;
    } else if count > 0 && decoder.wait().await?.success() {
        // Container duration can include a final video-only tail.
        tokio::io::copy(&mut tokio::io::repeat(0).take(remaining - count), &mut socket).await?;
    }
    Ok(())
}
