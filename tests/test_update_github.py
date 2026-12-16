"""Github — единственный источник. Частичный пакет не становится установщиком."""
import hashlib
import io
import json
from urllib.error import HTTPError

import pytest

from src.services.updates.catalog import Asset, Cancelled, Target, UpdateError

DATA = b"release binary" * 64000
ASSET = Asset(Target("desktop", "linux", "x64"), "v3.10.0", "3.10.0", "GigaAMTranscriber-linux-x64",
              len(DATA), hashlib.sha256(DATA).hexdigest(), 30100000)


class Response(io.BytesIO):
    def __init__(self, data, status=200, **headers):
        super().__init__(data)
        self.headers = headers
        self.status = status


def test_rejects_redirect_outside_github():
    from src.services.updates.github import validate_url

    validate_url(ASSET.url)
    validate_url("https://release-assets.githubusercontent.com/downloads/file?token=redacted")
    for url in ("http://github.com/app", "https://github.com.bad.example/",
                "https://example.net", "https://github.com@evil.org/", "file:///tmp/archive",
                "https://github.com:8000/dubr1k", "https://name:password@github.com/"):
        with pytest.raises(UpdateError):
            validate_url(url)


def test_partial_download_is_resumed_after_cancellation(tmp_path):
    from src.services.updates.github import download

    events = []
    with pytest.raises(Cancelled):
        download(ASSET, tmp_path, progress=lambda count, total: events.append(count),
                 cancelled=lambda: any(events), fetch=lambda *_: Response(DATA))
    assert 0 < events[-1] < len(DATA)
    assert not (tmp_path / ASSET.file).exists()

    def resume(url, start):
        assert url == ASSET.url and start == events[-1]
        return Response(DATA[start:], 206, **{"Content-Range": f"bytes {start}-{len(DATA)-1}/{len(DATA)}"})

    result = download(ASSET, tmp_path, fetch=resume)
    assert result.read_bytes() == DATA
    assert download(ASSET, tmp_path, fetch=lambda *_: pytest.fail("unnecessary request")) == result


@pytest.mark.parametrize("data", [b"x" * len(DATA), DATA + b"x", DATA[:30]], ids=["hash", "oversize", "short"])
def test_never_exposes_unverified_file(tmp_path, data):
    from src.services.updates.github import download

    with pytest.raises(UpdateError):
        download(ASSET, tmp_path, fetch=lambda *_: Response(data))
    assert not any(p for p in tmp_path.rglob(ASSET.file))


def test_corrupt_cached_package_ignored_and_200_restarts_from_zero(tmp_path):
    from src.services.updates.github import download

    result = download(ASSET, tmp_path, fetch=lambda *_: Response(DATA))
    result.write_bytes(b"bad")
    with pytest.raises(UpdateError):
        download(ASSET, tmp_path, fetch=lambda *_: Response(DATA[:24]))
    assert download(ASSET, tmp_path, fetch=lambda *_: Response(DATA)).read_bytes() == DATA


def test_legacy_release_can_report_current_but_must_never_install():
    from src.services.updates.github import check

    def legacy(url, *_):
        if url.endswith("/gigaam-updates.json"):
            raise HTTPError(url, 404, "missing", {}, None)
        assert url == "https://api.github.com/repos/dubr1k/GigaAMGUI/releases/latest"
        return Response(json.dumps({"tag_name": "v3.3.0", "assets": []}).encode())

    assert check(ASSET.target, "3.3.1", fetch=legacy).asset is None
    with pytest.raises(UpdateError):
        check(ASSET.target, "3.2.0", fetch=legacy)


def test_unavailable_or_tampered_catalog_is_not_reported_as_up_to_date():
    from src.services.updates.github import check

    def offline(*_):
        raise TimeoutError("network name and temporary token should not leak")

    with pytest.raises(UpdateError, match="GitHub") as exc:
        check(ASSET.target, "3.3.1", fetch=offline)
    assert "token" not in str(exc.value)
    with pytest.raises(UpdateError):
        check(ASSET.target, "3.3.1", fetch=lambda *_: Response(b"{}"))
