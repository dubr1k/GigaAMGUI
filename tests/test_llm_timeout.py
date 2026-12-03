"""Timeouts travel through the real API service to both HTTP protocols."""

import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest
import requests

from src.services import llm_service


@pytest.fixture
def llm_server():
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, _format, *args):
            pass

        def do_POST(self):
            payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            self.server.received.append((self.path, payload))
            anthropic = self.path == "/v1/messages"
            if not payload.get("stream"):
                content = {"content": [{"type": "text", "text": "hello world"}]} if anthropic else {
                    "choices": [{"message": {"content": "hello world"}}]
                }
                body = json.dumps(content).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return

            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            try:
                for index, text in enumerate(("hello", " world")):
                    if index:
                        time.sleep(self.server.delay)
                    event = {"type": "content_block_delta", "delta": {"type": "text_delta", "text": text}} if anthropic else {
                        "choices": [{"delta": {"content": text}}]
                    }
                    chunk = f"data: {json.dumps(event)}\n\n".encode()
                    self.wfile.write(f"{len(chunk):X}\r\n".encode() + chunk + b"\r\n")
                    self.wfile.flush()
                self.wfile.write(b"0\r\n\r\n")
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.received = []
    server.delay = 0
    thread = threading.Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()
    try:
        yield server
    finally:
        server.shutdown()
        server.server_close()
        thread.join()


def _settings(server, api):
    suffix = "/v1/messages" if api == "anthropic" else "/v1"
    return {
        "api_url": f"http://127.0.0.1:{server.server_port}{suffix}",
        "api_key": "test-key",
        "model": "test-model",
        "temperature": 0.2,
    }


@pytest.mark.parametrize("api", ["openai", "anthropic"])
@pytest.mark.parametrize("stream", [False, True])
@pytest.mark.parametrize("timeout", [None, 600])
def test_api_uses_configured_or_default_timeout(llm_server, monkeypatch, api, stream, timeout):
    settings = _settings(llm_server, api)
    if timeout is not None:
        settings["timeout"] = timeout
    sent = []
    post = requests.post

    def record_post(*args, **kwargs):
        sent.append(kwargs)
        return post(*args, **kwargs)

    monkeypatch.setattr(requests, "post", record_post)
    chunks = []
    result = llm_service.run_provider(
        settings, "transcript", "prompt", provider="API", strict_empty_cli=True,
        on_stream_chunk=chunks.append if stream else None,
    )

    assert result == "hello world"
    assert chunks == (["hello", " world"] if stream else [])
    assert sent[0]["timeout"] == (180 if timeout is None else timeout)
    assert sent[0]["stream"] is stream
    path, payload = llm_server.received[0]
    assert path == ("/v1/messages" if api == "anthropic" else "/v1/chat/completions")
    assert bool(payload.get("stream")) is stream


@pytest.mark.parametrize("api", ["openai", "anthropic"])
def test_stream_timeout_is_an_idle_read_limit(llm_server, api):
    llm_server.delay = 1.15
    settings = _settings(llm_server, api)
    settings["timeout"] = 1
    chunks = []
    with pytest.raises((requests.ConnectionError, requests.ReadTimeout), match="Read timed out"):
        llm_service.run_provider(
            settings, "transcript", "prompt", provider="API", strict_empty_cli=True,
            on_stream_chunk=chunks.append,
        )
    assert chunks == ["hello"]

    settings["timeout"] = 2
    chunks.clear()
    assert llm_service.run_provider(
        settings, "transcript", "prompt", provider="API", strict_empty_cli=True,
        on_stream_chunk=chunks.append,
    ) == "hello world"
    assert chunks == ["hello", " world"]


@pytest.mark.parametrize("value", [0, -1, True, 1.5, "", "0", "-2", "1.5", "bad", None])
def test_invalid_timeout_is_rejected_before_an_api_request(monkeypatch, value):
    def unexpected_request(*args, **kwargs):
        pytest.fail("invalid timeout reached the network")

    monkeypatch.setattr(requests, "post", unexpected_request)
    settings = {"api_url": "http://127.0.0.1/v1", "api_key": "key", "model": "model", "temperature": 0.2, "timeout": value}
    with pytest.raises(ValueError, match="positive"):
        llm_service.run_provider(settings, "transcript", "prompt", provider="API", strict_empty_cli=True)
