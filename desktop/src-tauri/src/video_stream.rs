//! WebKitGTK cannot reliably seek through a custom URI scheme. Serve just the
//! currently opened result over HTTP, not a directory or a user-supplied path.
//! Each lease has a fresh secret. A replacement aborts even in-flight reads.

mod audio;

use ring::rand::{SecureRandom, SystemRandom};
use std::fmt::Write as _;
use std::io::{self, SeekFrom};
use std::net::{Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use std::time::Duration;
use tauri::utils::config::Csp;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;
use tokio::task::JoinSet;

pub(crate) struct Lease {
    pub file_id: String,
    pub ticket: u64,
    path: String,
    // Not readable until FFmpeg has confirmed a non-cover video stream.
    pub mime: OnceLock<&'static str>,
    pub decoder: OnceLock<(PathBuf, [u8; 32])>,
    pub source: crate::transcript::Source,
}

pub(crate) type Current = watch::Receiver<Option<Arc<Lease>>>;

pub(crate) struct Stream {
    origin: String,
    active: watch::Sender<Option<Arc<Lease>>>,
    server: tauri::async_runtime::JoinHandle<()>,
}

impl Stream {
    pub fn bind(config: &mut tauri::Config) -> io::Result<Self> {
        let listener = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
        listener.set_nonblocking(true)?;
        let address = listener.local_addr()?;
        let origin = format!("http://{address}");
        // Grant only media loads on this process's exact loopback port. In
        // particular do not enable asset://, fetch, filesystem or shell access.
        if let Some(policy) = &mut config.app.security.csp {
            *policy = Csp::Policy(format!("{policy}; media-src 'self' {origin}"));
        }
        let (active, current) = watch::channel(None);
        let server = tauri::async_runtime::spawn(async move {
            if let Ok(listener) = TcpListener::from_std(listener) {
                serve(listener, address, current).await;
            }
        });
        Ok(Self { origin, active, server })
    }

    pub fn begin(&self, file_id: String, ticket: u64) -> Result<(Arc<Lease>, Current), String> {
        let mut bytes = [0; 24];
        SystemRandom::new().fill(&mut bytes).map_err(|_| "video_unavailable")?;
        let mut path = String::with_capacity(49);
        path.push('/');
        for byte in bytes { write!(path, "{byte:02x}").unwrap(); }
        let source = crate::transcript::source(&file_id).ok_or("source_unavailable")?;
        let lease = Arc::new(Lease { file_id, ticket, path, source, mime: OnceLock::new(), decoder: OnceLock::new() });
        self.active.send_replace(Some(lease.clone()));
        let mut current = self.active.subscribe();
        if !current.borrow_and_update().as_ref().is_some_and(|s| Arc::ptr_eq(s, &lease)) {
            return Err("video_closed".into());
        }
        Ok((lease, current))
    }

    pub fn url(&self, lease: &Lease) -> String { format!("{}{}", self.origin, lease.path) }

    pub fn current(&self) -> Current { self.active.subscribe() }

    pub fn revoke(&self, file_id: &str, ticket: Option<u64>) {
        self.active.send_if_modified(|slot| {
            if slot.as_ref().is_some_and(|s| s.file_id == file_id && ticket.is_none_or(|t| t == s.ticket)) {
                *slot = None;
                true
            } else { false }
        });
    }

    pub fn shutdown(&self) {
        self.active.send_replace(None);
        self.server.abort();
    }
}

async fn serve(listener: TcpListener, address: SocketAddr, mut current: Current) {
    let mut connections = JoinSet::new();
    let host: Arc<str> = address.to_string().into();
    let mut lease = current.borrow_and_update().clone();
    loop {
        tokio::select! {
            biased;
            result = current.changed() => {
                if result.is_err() { break; }
                connections.abort_all();
                lease = current.borrow_and_update().clone();
            }
            _ = connections.join_next(), if !connections.is_empty() => {}
            client = listener.accept(), if connections.len() < 8 => {
                let Ok((socket, _)) = client else { break };
                if let Some(source) = &lease {
                    connections.spawn(reply(socket, host.clone(), source.clone()));
                }
            }
        }
    }
}

// Inclusive HTTP byte ranges. Multipart requests are not used by the player.
fn byte_range(raw: &str, size: u64) -> Option<(u64, u64)> {
    let (a, b) = raw.strip_prefix("bytes=")?.split_once('-')?;
    if size == 0 || !a.bytes().chain(b.bytes()).all(|v| v.is_ascii_digit()) { return None; }
    if a.is_empty() {
        let len = b.parse::<u64>().ok()?;
        return (len > 0).then_some((size.saturating_sub(len), size - 1));
    }
    let start = a.parse::<u64>().ok()?;
    let end = if b.is_empty() { size - 1 } else { b.parse::<u64>().ok()?.min(size - 1) };
    (start <= end).then_some((start, end))
}

fn authorized<'a>(request: &httparse::Request<'_, 'a>, host: &str, path: &str) -> Option<(bool, Option<&'a str>)> {
    if !matches!(request.method, Some("GET" | "HEAD")) { return None; }
    let audio_only = match request.path?.strip_prefix(path)? {
        "" => false,
        "/audio" => true,
        _ => return None,
    };
    let mut found_host = false;
    let mut range = None;
    for h in request.headers.iter() {
        if h.name.eq_ignore_ascii_case("host") {
            if found_host || h.value != host.as_bytes() { return None; }
            found_host = true;
        } else if h.name.eq_ignore_ascii_case("range") {
            if range.is_some() { return None; }
            range = Some(std::str::from_utf8(h.value).ok()?);
        } else if h.name.eq_ignore_ascii_case("origin") {
            if !matches!(h.value, b"tauri://localhost" | b"http://tauri.localhost" | b"https://tauri.localhost") { return None; }
        } else if h.name.eq_ignore_ascii_case("sec-fetch-dest") && h.value != b"video" && !(audio_only && h.value == b"audio") {
            return None;
        }
    }
    found_host.then_some((audio_only, range))
}

async fn read_head(socket: &mut TcpStream, buf: &mut [u8]) -> io::Result<usize> {
    let mut used = 0;
    while used < buf.len() {
        let n = socket.read(&mut buf[used..]).await?;
        if n == 0 { break; }
        let from = used.saturating_sub(3);
        used += n;
        if buf[from..used].windows(4).any(|s| s == b"\r\n\r\n") { break; }
    }
    Ok(used)
}

async fn reply(mut socket: TcpStream, host: Arc<str>, lease: Arc<Lease>) -> io::Result<()> {
    const DENIED: &[u8] = b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
    let mut buf = [0; 8192];
    let count = tokio::time::timeout(Duration::from_secs(5), read_head(&mut socket, &mut buf)).await??;
    let mut headers = [httparse::EMPTY_HEADER; 48];
    let mut request = httparse::Request::new(&mut headers);
    if !matches!(request.parse(&buf[..count]), Ok(httparse::Status::Complete(_))) {
        return socket.write_all(DENIED).await;
    }
    let (Some(&mime), Some((audio_only, range))) = (lease.mime.get(), authorized(&request, &host, &lease.path)) else {
        return socket.write_all(DENIED).await;
    };
    let check = lease.clone();
    let opened = tokio::task::spawn_blocking(move || crate::transcript::verified_file(&check.file_id));
    let Ok(Ok((source, file))) = opened.await else { return socket.write_all(DENIED).await };
    if source != lease.source || (audio_only && lease.decoder.get().is_none()) { return socket.write_all(DENIED).await; }
    let mut file = tokio::fs::File::from_std(file);
    let (mime, wav, size) = if audio_only {
        let (header, len) = audio::header(source.duration_ms)?;
        ("audio/wav", Some(header), len)
    } else {
        (mime, None, file.metadata().await?.len())
    };
    let (status, start, length, content_range) = if let Some(raw) = range {
        let Some((start, end)) = byte_range(raw, size) else {
            let response = format!("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */{size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            return socket.write_all(response.as_bytes()).await;
        };
        ("206 Partial Content", start, end - start + 1, format!("Content-Range: bytes {start}-{end}/{size}\r\n"))
    } else {
        ("200 OK", 0, size, String::new())
    };
    let head = format!("HTTP/1.1 {status}\r\nContent-Type: {mime}\r\nContent-Length: {length}\r\n{content_range}\
        Accept-Ranges: bytes\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\
        Content-Security-Policy: default-src 'none'; sandbox\r\nConnection: close\r\n\r\n");
    socket.write_all(head.as_bytes()).await?;
    if request.method == Some("GET") {
        if let Some(header) = wav {
            let path = std::path::absolute(source.path)?;
            return audio::write(socket, lease, path, &header, start, length).await;
        }
        file.seek(SeekFrom::Start(start)).await?;
        tokio::io::copy(&mut file.take(length), &mut socket).await?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ranges_cover_suffixes_open_ends_and_invalid_positions() {
        assert_eq!(byte_range("bytes=0-0", 12), Some((0, 0)));
        assert_eq!(byte_range("bytes=7-", 12), Some((7, 11)));
        assert_eq!(byte_range("bytes=4-111", 12), Some((4, 11)));
        assert_eq!(byte_range("bytes=-3", 12), Some((9, 11)));
        assert_eq!(byte_range("bytes=-100", 12), Some((0, 11)));
        for raw in ["bytes=-0", "bytes=12-", "bytes=5-3", "bytes=+0-2", "bytes=0-2,4-5", "bytes=-", "bytes=0-18446744073709551616"] {
            assert_eq!(byte_range(raw, 12), None, "{raw}");
        }
    }

    #[tokio::test]
    async fn only_active_verified_file_can_be_streamed() {
        let mut config = tauri::Config::default();
        config.app.security.csp = Some(Csp::Policy("default-src 'self'".into()));
        let stream = Stream::bind(&mut config).unwrap();
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("private.bin");
        let id = "video-stream-scope";
        std::fs::write(&path, b"0123456789").unwrap();
        crate::transcript::register_batch(vec![crate::transcript::ResultSource {
            file_id: id.into(), path: path.clone(), duration_ms: 1000, segments: vec![], languages: vec![],
        }]);
        let (lease, _) = stream.begin(id.into(), 5).unwrap();
        let url = stream.url(&lease);
        let client = reqwest::Client::builder().no_proxy().build().unwrap();
        assert_eq!(client.get(&url).send().await.unwrap().status(), 404);
        lease.mime.set("video/mp4").unwrap();
        let response = client.get(&url).header("Range", "bytes=2-5").send().await.unwrap();
        assert_eq!(response.status(), 206);
        assert_eq!(response.headers()["Content-Range"], "bytes 2-5/10");
        assert_eq!(response.bytes().await.unwrap().as_ref(), b"2345");
        assert_eq!(client.head(&url).send().await.unwrap().headers()["Content-Length"], "10");
        assert_eq!(client.get(&url).header("Range", "bytes=10-").send().await.unwrap().status(), 416);
        for request in [client.get(format!("{}/private.bin", stream.origin)), client.get(&url).header("Origin", "https://example.com"),
            client.get(&url).header("Host", "example.com"), client.get(&url).header("Sec-Fetch-Dest", "document"), client.post(&url)] {
            assert_eq!(request.send().await.unwrap().status(), 404);
        }
        std::fs::write(&path, b"new secret").unwrap();
        assert_eq!(client.get(&url).send().await.unwrap().status(), 404);
        std::fs::write(&path, b"0123456789").unwrap();
        let (next, _) = stream.begin(id.into(), 6).unwrap();
        next.mime.set("video/mp4").unwrap();
        stream.revoke(id, Some(5));
        assert_eq!(client.get(&url).send().await.unwrap().status(), 404);
        assert_eq!(client.get(stream.url(&next)).send().await.unwrap().bytes().await.unwrap().as_ref(), b"0123456789");
        stream.revoke(id, Some(6));
        assert!(stream.current().borrow().is_none());
        stream.shutdown();
        crate::transcript::remove(id);
    }
}
