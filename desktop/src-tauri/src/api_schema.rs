use std::io::{ErrorKind, Write};
use std::path::Path;
use std::time::Duration;

use reqwest::{Client, Response, StatusCode};
use serde_json::Value;
use tauri_plugin_dialog::DialogExt;
use tokio::sync::oneshot;

const SCHEMA_URL: &str = "http://127.0.0.1:8000/openapi.json";
const MAX_SCHEMA_BYTES: usize = 4 * 1024 * 1024;
const TOO_LARGE: &str = "Схема OpenAPI превышает 4 МиБ.";
const INVALID_JSON: &str = "Локальный API вернул некорректный JSON.";
const INVALID_SCHEMA: &str = "Ответ локального API не является схемой OpenAPI.";
const SAVE_FAILED: &str = "Не удалось сохранить файл. Проверьте права доступа и свободное место.";
const FILE_EXISTS: &str = "Файл уже существует. Выберите новое имя, чтобы не перезаписать его.";

// Only successfully validated responses can reach the file-writing function.
struct OpenApiSchema(String);

fn schema_client() -> Result<Client, String> {
    Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(3))
        .timeout(Duration::from_secs(15))
        .build()
        .map_err(|_| "Не удалось подготовить запрос к локальному API.".to_string())
}

fn is_openapi_version(version: &str) -> bool {
    let mut parts = version.split('.');
    let numeric = |part: &str| !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_digit());
    parts.next() == Some("3")
        && parts.next().is_some_and(numeric)
        && parts.next().is_some_and(numeric)
        && parts.next().is_none()
}

fn parse_schema(bytes: Vec<u8>) -> Result<OpenApiSchema, String> {
    if bytes.len() > MAX_SCHEMA_BYTES {
        return Err(TOO_LARGE.into());
    }
    let text = String::from_utf8(bytes).map_err(|_| INVALID_JSON.to_string())?;
    let document: Value = serde_json::from_str(&text).map_err(|_| INVALID_JSON.to_string())?;
    let valid_version = document.get("openapi").and_then(Value::as_str).is_some_and(is_openapi_version);
    let info = document.get("info");
    let nonempty_info = |key| {
        info.and_then(|value| value.get(key))
            .and_then(Value::as_str)
            .is_some_and(|value| !value.trim().is_empty())
    };
    if !valid_version
        || !nonempty_info("title")
        || !nonempty_info("version")
        || !document.get("paths").is_some_and(Value::is_object)
    {
        return Err(INVALID_SCHEMA.into());
    }
    Ok(OpenApiSchema(text))
}

async fn read_schema_response(mut response: Response) -> Result<OpenApiSchema, String> {
    let status = response.status();
    if status.is_redirection() {
        return Err("Локальный API перенаправил запрос. Перенаправления запрещены.".into());
    }
    if status == StatusCode::UNAUTHORIZED || status == StatusCode::FORBIDDEN {
        return Err("Доступ к схеме локального API запрещён.".into());
    }
    if status != StatusCode::OK {
        return Err("Локальный API не вернул схему OpenAPI.".into());
    }
    if response.content_length().is_some_and(|size| size > MAX_SCHEMA_BYTES as u64) {
        return Err(TOO_LARGE.into());
    }

    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| "Не удалось прочитать ответ локального API.".to_string())? {
        if chunk.len() > MAX_SCHEMA_BYTES - bytes.len() {
            return Err(TOO_LARGE.into());
        }
        bytes.extend_from_slice(&chunk);
    }
    parse_schema(bytes)
}

fn save_schema(path: &Path, schema: &OpenApiSchema) -> Result<(), String> {
    if !path.is_absolute() || path.file_name().is_none() {
        return Err("Не удалось использовать выбранный путь для сохранения.".into());
    }
    let parent = path.parent().ok_or_else(|| "Не удалось использовать выбранный путь для сохранения.".to_string())?;
    let mut temporary = tempfile::NamedTempFile::new_in(parent).map_err(|_| SAVE_FAILED.to_string())?;
    temporary.write_all(schema.0.as_bytes()).map_err(|_| SAVE_FAILED.to_string())?;
    temporary.flush().map_err(|_| SAVE_FAILED.to_string())?;
    temporary.persist_noclobber(path).map_err(|error| {
        if error.error.kind() == ErrorKind::AlreadyExists {
            FILE_EXISTS.to_string()
        } else {
            SAVE_FAILED.to_string()
        }
    })?;
    Ok(())
}

/// Fetches the separately started Python API's schema, then lets the user save it.
/// The native dialog owns the path; neither a destination nor a payload comes from JS.
#[tauri::command]
pub async fn api_schema_download(app: tauri::AppHandle) -> Result<bool, String> {
    let response = schema_client()?.get(SCHEMA_URL).send().await.map_err(|error| {
        if error.is_timeout() {
            "Время ожидания локального API истекло.".to_string()
        } else {
            "Не удалось подключиться к локальному API по адресу 127.0.0.1:8000.".to_string()
        }
    })?;
    let schema = read_schema_response(response).await?;

    let (sender, receiver) = oneshot::channel();
    app.dialog()
        .file()
        .set_title("Сохранить схему OpenAPI")
        .set_file_name("openapi.json")
        .add_filter("JSON", &["json"])
        .save_file(move |path| {
            let _ = sender.send(path);
        });
    let Some(selected) = receiver.await.map_err(|_| "Не удалось открыть диалог сохранения.".to_string())? else {
        return Ok(false);
    };
    let path = selected.into_path().map_err(|_| "Не удалось использовать выбранный путь для сохранения.".to_string())?;
    tauri::async_runtime::spawn_blocking(move || save_schema(&path, &schema))
        .await
        .map_err(|_| SAVE_FAILED.to_string())??;
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Read;
    use std::net::TcpListener;
    use std::thread::{self, JoinHandle};

    const VALID: &str = r#"{"openapi":"3.1.0","info":{"title":"GigaAM API","version":"3.0.2"},"paths":{"/v1/audio/transcriptions":{}}}"#;

    fn serve(response: Vec<u8>) -> (String, JoinHandle<String>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let worker = thread::spawn(move || {
            let (mut socket, _) = listener.accept().unwrap();
            socket.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
            let mut request = Vec::new();
            let mut buffer = [0u8; 1024];
            while !request.ends_with(b"\r\n\r\n") && request.len() < 8192 {
                let count = socket.read(&mut buffer).unwrap();
                if count == 0 {
                    break;
                }
                request.extend_from_slice(&buffer[..count]);
            }
            // The client may reject oversized responses before the body is sent.
            let _ = socket.write_all(&response);
            String::from_utf8(request).unwrap()
        });
        (format!("http://{address}/openapi.json"), worker)
    }

    fn ok_response(body: &[u8]) -> Vec<u8> {
        let mut response = format!("HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len()).into_bytes();
        response.extend_from_slice(body);
        response
    }

    async fn receive(response: Vec<u8>) -> (Result<OpenApiSchema, String>, String) {
        let (url, server) = serve(response);
        let response = schema_client().unwrap().get(url).send().await.unwrap();
        let result = read_schema_response(response).await;
        (result, server.join().unwrap())
    }

    #[test]
    fn validates_openapi_json_and_size() {
        assert_eq!(SCHEMA_URL, "http://127.0.0.1:8000/openapi.json");
        assert_eq!(parse_schema(VALID.as_bytes().to_vec()).unwrap().0, VALID);
        for invalid in [
            r#"{}"#,
            r#"{"openapi":"3.1.0","info":{"title":"API","version":"1"},"paths":[]}"#,
            r#"{"openapi":"3.bad.0","info":{"title":"API","version":"1"},"paths":{}}"#,
            r#"{"openapi":"3.1.0","info":{"title":" ","version":"1"},"paths":{}}"#,
            r#"{"openapi":"3.1.0","info":{"title":"API"},"paths":{}}"#,
        ] {
            assert_eq!(parse_schema(invalid.as_bytes().to_vec()).err().unwrap(), INVALID_SCHEMA);
        }
        assert_eq!(parse_schema(b"{bad json".to_vec()).err().unwrap(), INVALID_JSON);
        assert_eq!(parse_schema(vec![0xff]).err().unwrap(), INVALID_JSON);
        assert_eq!(parse_schema(vec![b' '; MAX_SCHEMA_BYTES + 1]).err().unwrap(), TOO_LARGE);
        let mut max_size = VALID.as_bytes().to_vec();
        max_size.resize(MAX_SCHEMA_BYTES, b' ');
        assert!(parse_schema(max_size).is_ok());
    }

    #[tokio::test]
    async fn fetches_valid_schema_without_credentials() {
        let (result, request) = receive(ok_response(VALID.as_bytes())).await;
        assert_eq!(result.unwrap().0, VALID);
        let request = request.to_ascii_lowercase();
        assert!(request.starts_with("get /openapi.json http/1.1\r\n"));
        assert!(!request.contains("\r\nauthorization:"));
        assert!(!request.contains("\r\ncookie:"));
        assert!(!request.contains("\r\nproxy-authorization:"));
    }

    #[tokio::test]
    async fn refuses_redirects_and_never_echoes_server_data() {
        let target = TcpListener::bind("127.0.0.1:0").unwrap();
        target.set_nonblocking(true).unwrap();
        let response = format!(
            "HTTP/1.1 302 Found\r\nLocation: http://{}/?secret=do-not-leak\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            target.local_addr().unwrap()
        ).into_bytes();
        let (result, _) = receive(response).await;
        let error = result.err().unwrap();
        assert_eq!(error, "Локальный API перенаправил запрос. Перенаправления запрещены.");
        assert!(!error.contains("do-not-leak"));
        assert_eq!(target.accept().unwrap_err().kind(), ErrorKind::WouldBlock);

        let (result, _) = receive(b"HTTP/1.1 401 Unauthorized\r\nContent-Length: 11\r\nConnection: close\r\n\r\nsecret-data".to_vec()).await;
        let error = result.err().unwrap();
        assert_eq!(error, "Доступ к схеме локального API запрещён.");
        assert!(!error.contains("secret-data"));
    }

    #[tokio::test]
    async fn rejects_oversized_declared_and_streamed_responses() {
        let declared = format!(
            "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            MAX_SCHEMA_BYTES + 1
        ).into_bytes();
        let (result, _) = receive(declared).await;
        assert_eq!(result.err().unwrap(), TOO_LARGE);

        let mut chunked = format!(
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n{:x}\r\n",
            MAX_SCHEMA_BYTES + 1
        ).into_bytes();
        chunked.resize(chunked.len() + MAX_SCHEMA_BYTES + 1, b' ');
        chunked.extend_from_slice(b"\r\n0\r\n\r\n");
        let (result, _) = receive(chunked).await;
        assert_eq!(result.err().unwrap(), TOO_LARGE);
    }

    #[test]
    fn saves_exact_schema_without_overwriting_or_leaving_staging_files() {
        let directory = tempfile::tempdir().unwrap();
        let destination = directory.path().join("openapi.json");
        let schema = parse_schema(VALID.as_bytes().to_vec()).unwrap();
        save_schema(&destination, &schema).unwrap();
        assert_eq!(std::fs::read(&destination).unwrap(), VALID.as_bytes());
        assert_eq!(save_schema(&destination, &schema).unwrap_err(), FILE_EXISTS);
        assert_eq!(std::fs::read(&destination).unwrap(), VALID.as_bytes());
        assert_eq!(std::fs::read_dir(directory.path()).unwrap().count(), 1);
        assert!(save_schema(Path::new("relative.json"), &schema).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn does_not_follow_a_preexisting_dangling_symlink() {
        let directory = tempfile::tempdir().unwrap();
        let link = directory.path().join("openapi.json");
        let target = directory.path().join("target.json");
        std::os::unix::fs::symlink(&target, &link).unwrap();
        let schema = parse_schema(VALID.as_bytes().to_vec()).unwrap();
        assert_eq!(save_schema(&link, &schema).unwrap_err(), FILE_EXISTS);
        assert!(!target.exists());
    }
}
