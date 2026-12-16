"""Токен GitHub в CI выдаётся по минимуму.

Сборочные job'ы выполняют setup.py gigaam из git и скачивают ffmpeg по
плавающей ссылке; раньше у них был workflow-wide `contents: write`, а checkout
оставлял токен в .git/config. Запись нужна только job'у публикации релиза.
Проверяем также структуру YAML и область действия ключа подписи каталога.
"""

import re
from pathlib import Path

import pytest
import yaml

WORKFLOWS = Path(__file__).resolve().parent.parent / ".github" / "workflows"


def _workflow_files():
    return sorted(path for path in WORKFLOWS.glob("*.yml") if ".sync-conflict-" not in path.name)


@pytest.mark.parametrize(("filename", "job"), [
    ("build.yml", "publish-release"), ("publish-release.yml", "publish"),
])
def test_catalog_is_signed_before_publication_with_step_scoped_secret(filename, job):
    source = (WORKFLOWS / filename).read_text(encoding="utf-8")
    steps = yaml.safe_load(source)["jobs"][job]["steps"]
    sign, = [i for i, step in enumerate(steps) if "scripts/release_catalog.py" in step.get("run", "")]
    upload, = [i for i, step in enumerate(steps) if "scripts/publish_release_assets.sh" in step.get("run", "")]
    assert sign < upload
    assert source.count("secrets.GIGAAM_UPDATE_KEY_B64") == 1
    assert steps[sign]["env"]["GIGAAM_UPDATE_KEY_B64"] == "${{ secrets.GIGAAM_UPDATE_KEY_B64 }}"
    assert '--commit "$VERIFIED_TAG_SHA"' in steps[sign]["run"]


def test_build_workflow_defaults_to_read_only_token():
    text = (WORKFLOWS / "build.yml").read_text(encoding="utf-8")
    top_level = text.split("\njobs:", 1)[0]
    assert re.search(r"^permissions:\n  contents: read$", top_level, re.M)
    assert "contents: write" not in top_level


def test_only_release_publishing_jobs_can_write():
    for path in _workflow_files():
        text = path.read_text(encoding="utf-8")
        for match in re.finditer(r"contents: write", text):
            preceding = text[: match.start()]
            job = re.findall(r"^  ([a-z][a-z0-9-]*):$", preceding, re.M)
            assert job and job[-1] in {"publish-release", "publish"}, (path.name, job[-1:] )


def test_every_checkout_drops_persisted_credentials():
    for path in _workflow_files():
        lines = path.read_text(encoding="utf-8").splitlines()
        for index, line in enumerate(lines):
            if "uses: actions/checkout@" not in line:
                continue
            following = lines[index + 1 :]
            end = next(
                (i for i, value in enumerate(following) if re.match(r"^\s*-\s+(?:name|uses|run|id):", value)),
                len(following),
            )
            assert re.search(r"^\s+persist-credentials:\s*false\s*$", "\n".join(following[:end]), re.M), (
                f"{path.name}:{index + 1}"
            )
