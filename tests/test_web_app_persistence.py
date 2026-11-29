import asyncio
import importlib
import os

import pytest
from fastapi import HTTPException

try:
    from fastapi.testclient import TestClient
    _HAS_CLIENT = True
except Exception:  # pragma: no cover
    _HAS_CLIENT = False

os.environ.setdefault("WEB_SECRET", "x" * 32)
os.environ.setdefault("WEB_USERNAME", "test-user")
os.environ.setdefault("WEB_PASSWORD", "test-password")

web_app = importlib.import_module("web.web_app")
from src.config import DIARIZATION_BACKEND  # noqa: E402
from src.services import transcription_service  # noqa: E402
from src.utils.atomic_json import load_json, save_json_atomic  # noqa: E402
from web import jobs  # noqa: E402
from web.routes import llm as llm_routes  # noqa: E402
from web.routes import tasks as tasks_routes  # noqa: E402
from web.routes import transcribe as transcribe_routes  # noqa: E402
from web.state import STATIC_DIR, state  # noqa: E402
from web.task_registry import TASK_RECOVERY_MESSAGE, registry  # noqa: E402


@pytest.fixture
def web_state(tmp_path, monkeypatch):
    upload_dir = tmp_path / "uploads"
    results_dir = tmp_path / "results"
    upload_dir.mkdir()
    results_dir.mkdir()

    monkeypatch.setattr(state, "upload_dir", upload_dir)
    monkeypatch.setattr(state, "results_dir", results_dir)
    monkeypatch.setattr(state, "api_keys_file", tmp_path / ".api_keys")  # lifespan создаёт файл ключей
    registry.tasks.clear()
    registry.logs.clear()
    registry.deleted.clear()

    yield upload_dir, results_dir

    registry.tasks.clear()
    registry.logs.clear()
    registry.deleted.clear()


def _task(task_id: str, user: str, status: str = "completed") -> dict:
    return {
        "task_id": task_id,
        "status": status,
        "created_at": "2026-01-01T00:00:00",
        "started_at": None,
        "completed_at": None,
        "progress": 100 if status == "completed" else 5,
        "filename": f"{task_id}.mp3",
        "file_size": 10,
        "message": "ok",
        "stage": "Готово" if status == "completed" else "Подготовка...",
        "output_formats": ["txt"],
        "enable_diarization": False,
        "diarization_backend": "pyannote",
        "num_speakers": None,
        "user": user,
    }


def test_register_task_persists_authenticated_user(web_state):
    # Given: пустое серверное хранилище Web GUI.
    # When: задача регистрируется для конкретного пользователя.
    registry.register("task-alice", "voice.mp3", 128, "alice")

    # Then: JSON-индекс содержит владельца задачи и переживёт закрытие вкладки.
    index = load_json(str(state.tasks_index_path), {})
    assert index["task-alice"]["user"] == "alice"
    assert index["task-alice"]["filename"] == "voice.mp3"
    assert index["task-alice"]["diarization_backend"] == DIARIZATION_BACKEND


def test_web_frontend_posts_selected_diarization_backend():
    html = (STATIC_DIR / "index.html").read_text(encoding="utf-8")
    javascript = (STATIC_DIR / "app.js").read_text(encoding="utf-8")

    assert 'option value="pyannote-community"' in html
    assert 'option value="pyannote"' not in html
    assert 'option value="sortformer"' in html
    assert "formData.append('diarization_backend', diarBackend)" in javascript


def test_web_frontend_posts_selected_asr_runtime():
    html = (STATIC_DIR / "index.html").read_text(encoding="utf-8")
    javascript = (STATIC_DIR / "app.js").read_text(encoding="utf-8")

    assert 'id="asrBackend"' in html
    assert 'id="asrModel"' in html
    assert 'id="onnxProvider"' in html
    assert "formData.append('asr_backend', asrBackend)" in javascript
    assert "formData.append('asr_model', asrModel)" in javascript
    assert "formData.append('onnx_provider', onnxProvider)" in javascript


def test_web_frontend_posts_subtitle_options():
    html = (STATIC_DIR / "index.html").read_text(encoding="utf-8")
    javascript = (STATIC_DIR / "app.js").read_text(encoding="utf-8")

    assert 'id="subtitle-sentence-split"' in html
    assert 'id="subtitle-max-lines"' in html
    assert 'id="subtitle-max-width"' in html
    assert html.count('class="subtitle-setting"') == 2
    assert html.count('class="input subtitle-number"') == 2
    assert "formData.append('subtitle_sentence_split', subtitleSentenceSplit)" in javascript
    assert "formData.append('subtitle_max_lines', subtitleMaxLines)" in javascript
    assert "formData.append('subtitle_max_width', subtitleMaxWidth)" in javascript


def test_download_endpoint_forwards_validated_subtitle_options(monkeypatch):
    selection = transcription_service.AsrSelection(
        backend="auto",
        model="v3_e2e_rnnt",
        onnx_provider="auto",
    )
    monkeypatch.setattr(
        transcription_service,
        "normalize_asr_selection",
        lambda *_args, **_kwargs: selection,
    )
    monkeypatch.setattr(registry, "tasks", {})
    monkeypatch.setattr(registry, "logs", {})
    monkeypatch.setattr(registry, "persist", lambda: None)
    captured = {}

    async def fake_download(*args):
        captured["subtitle_options"] = args[-1]

    monkeypatch.setattr(jobs, "download_and_process", fake_download)

    async def scenario():
        response = await transcribe_routes.download_from_url(
            request=None,
            user="alice",
            url="https://example.com/media",
            output_formats="srt",
            enable_diarization=False,
            diarization_backend="pyannote",
            num_speakers="",
            asr_backend="",
            asr_model="",
            onnx_provider="",
            subtitle_sentence_split=False,
            subtitle_max_lines=3,
            subtitle_max_width=72,
        )
        await asyncio.sleep(0)
        return response

    response = asyncio.run(scenario())

    assert response["task_id"] in registry.tasks
    options = captured["subtitle_options"]
    assert options.sentence_split is False
    assert options.max_line_count == 3
    assert options.max_line_width == 72


def test_download_endpoint_rejects_invalid_subtitle_limits(monkeypatch):
    selection = transcription_service.AsrSelection(
        backend="auto",
        model="v3_e2e_rnnt",
        onnx_provider="auto",
    )
    monkeypatch.setattr(
        transcription_service,
        "normalize_asr_selection",
        lambda *_args, **_kwargs: selection,
    )

    async def scenario():
        with pytest.raises(HTTPException) as exc_info:
            await transcribe_routes.download_from_url(
                request=None,
                user="alice",
                url="https://example.com/media",
                output_formats="srt",
                enable_diarization=False,
                diarization_backend="pyannote",
                num_speakers="",
                asr_backend="",
                asr_model="",
                onnx_provider="",
                subtitle_sentence_split=True,
                subtitle_max_lines=0,
                subtitle_max_width=64,
            )
        return exc_info.value

    error = asyncio.run(scenario())
    assert error.status_code == 400
    assert "max_line_count" in error.detail


def test_upload_endpoint_forwards_validated_subtitle_options(monkeypatch, tmp_path):
    selection = transcription_service.AsrSelection(
        backend="auto",
        model="v3_e2e_rnnt",
        onnx_provider="auto",
    )
    monkeypatch.setattr(
        transcription_service,
        "normalize_asr_selection",
        lambda *_args, **_kwargs: selection,
    )
    monkeypatch.setattr(registry, "tasks", {})
    monkeypatch.setattr(registry, "logs", {})
    monkeypatch.setattr(registry, "persist", lambda: None)
    captured = {}

    async def fake_save_upload(_file, _request):
        return "upload-task", tmp_path / "sample.wav", "sample.wav", 123

    async def fake_process(*args):
        captured["subtitle_options"] = args[-1]

    monkeypatch.setattr(transcribe_routes, "_save_upload", fake_save_upload)
    monkeypatch.setattr(jobs, "process_transcription", fake_process)

    class _File:
        filename = "sample.wav"  # имена проверяются до сохранения

    async def scenario():
        response = await transcribe_routes.upload_files(
            request=None,
            files=[_File()],
            output_formats="srt,vtt",
            enable_diarization=False,
            diarization_backend="pyannote",
            num_speakers="",
            asr_backend="",
            asr_model="",
            onnx_provider="",
            subtitle_sentence_split=False,
            subtitle_max_lines=4,
            subtitle_max_width=80,
            user="alice",
        )
        await asyncio.sleep(0)
        return response

    response = asyncio.run(scenario())

    assert response["tasks"][0]["task_id"] == "upload-task"
    assert registry.tasks["upload-task"]["subtitle_options"] == {
        "sentence_split": False,
        "max_line_count": 4,
        "max_line_width": 80,
    }
    options = captured["subtitle_options"]
    assert options.sentence_split is False
    assert options.max_line_count == 4
    assert options.max_line_width == 80


def test_restore_marks_active_task_failed_and_preserves_user(web_state):
    # Given: сервер был остановлен, пока пользовательская задача была в обработке.
    save_json_atomic(str(state.tasks_index_path), {"task-alice": _task("task-alice", "alice", "processing")})

    # When: Web GUI восстанавливает индекс задач при старте.
    restored = registry.restore_from_index()

    # Then: задача остаётся привязанной к пользователю и становится завершённой ошибкой рестарта.
    assert restored is True
    assert registry.tasks["task-alice"]["user"] == "alice"
    assert registry.tasks["task-alice"]["status"] == "failed"
    assert registry.tasks["task-alice"]["message"] == TASK_RECOVERY_MESSAGE


def test_legacy_meta_restore_uses_configured_single_user(web_state):
    _, results_dir = web_state
    task_dir = results_dir / "legacy-task"
    task_dir.mkdir()
    save_json_atomic(str(task_dir / "meta.json"), {
        "task_id": "legacy-task",
        "filename": "legacy.mp3",
        "created_at": "2026-01-01T00:00:00",
        "completed_at": "2026-01-01T00:01:00",
        "output_formats": ["txt"],
        "subtitle_options": {
            "sentence_split": False,
            "max_line_count": 3,
            "max_line_width": 72,
        },
    })

    # When: старые результаты без поля user восстанавливаются из meta.json.
    restored = registry.restore_from_results()

    # Then: в однопользовательском Web GUI история остаётся видимой текущему пользователю.
    assert restored is True
    assert registry.tasks["legacy-task"]["user"] == state.username
    assert registry.tasks["legacy-task"]["status"] == "completed"
    assert registry.tasks["legacy-task"]["subtitle_options"] == {
        "sentence_split": False,
        "max_line_count": 3,
        "max_line_width": 72,
    }


def test_restore_merges_index_and_result_metadata(web_state):
    _, results_dir = web_state
    save_json_atomic(str(state.tasks_index_path), {"indexed-task": _task("indexed-task", "alice")})

    task_dir = results_dir / "meta-only-task"
    task_dir.mkdir()
    save_json_atomic(str(task_dir / "meta.json"), {
        "task_id": "meta-only-task",
        "filename": "meta-only.mp3",
        "created_at": "2026-01-01T00:00:00",
        "completed_at": "2026-01-01T00:01:00",
        "output_formats": ["txt"],
        "user": "alice",
    })

    # When: startup restore sees both an index and a result directory missing from that index.
    registry.restore()

    # Then: both task sources are visible instead of choosing only one source.
    assert set(registry.tasks) == {"indexed-task", "meta-only-task"}
    assert registry.tasks["meta-only-task"]["user"] == "alice"


def test_user_cannot_access_other_users_task(web_state):
    # Given: задача принадлежит другому пользователю.
    registry.tasks["task-bob"] = _task("task-bob", "bob")

    # When / Then: прямой доступ текущего пользователя маскируется под 404.
    with pytest.raises(HTTPException) as exc:
        tasks_routes._user_task_or_404("task-bob", "alice")
    assert exc.value.status_code == 404


def test_delete_all_removes_only_current_user_data(web_state):
    upload_dir, results_dir = web_state
    registry.tasks["task-alice"] = _task("task-alice", "alice")
    registry.tasks["task-bob"] = _task("task-bob", "bob")
    registry.logs["task-alice"] = ["alice log"]
    registry.logs["task-bob"] = ["bob log"]

    (upload_dir / "task-alice_task-alice.mp3").write_bytes(b"alice")
    (upload_dir / "task-bob_task-bob.mp3").write_bytes(b"bob")
    (results_dir / "task-alice").mkdir()
    (results_dir / "task-bob").mkdir()

    # When: пользователь очищает все свои данные.
    response = asyncio.run(tasks_routes.delete_all_tasks(status_filter="all", user="alice"))

    # Then: удалены только его задачи, файлы и логи; чужая история сохранена.
    assert response == {"ok": True, "removed": 1}
    assert "task-alice" not in registry.tasks
    assert "task-bob" in registry.tasks
    assert not (upload_dir / "task-alice_task-alice.mp3").exists()
    assert (upload_dir / "task-bob_task-bob.mp3").exists()
    assert not (results_dir / "task-alice").exists()
    assert (results_dir / "task-bob").exists()
    assert "task-alice" not in registry.logs
    assert load_json(str(state.tasks_index_path), {}) == {"task-bob": registry.tasks["task-bob"]}


def test_active_delete_all_leaves_persistent_tombstone_until_worker_cleanup(web_state):
    upload_dir, results_dir = web_state
    registry.tasks["task-alice"] = _task("task-alice", "alice", "processing")
    (upload_dir / "task-alice_task-alice.mp3").write_bytes(b"alice")
    (results_dir / "task-alice").mkdir()

    # When: пользователь удаляет все данные, пока задача ещё может выполняться в executor.
    response = asyncio.run(tasks_routes.delete_all_tasks(status_filter="all", user="alice"))

    # Then: задача удалена из видимой истории, а tombstone сохранён до выхода фонового worker.
    assert response == {"ok": True, "removed": 1}
    assert "task-alice" not in registry.tasks
    assert load_json(str(state.deleted_tasks_path), []) == ["task-alice"]
    assert not (upload_dir / "task-alice_task-alice.mp3").exists()
    assert not (results_dir / "task-alice").exists()

    # When: фоновый worker завершает обработку и делает финальную уборку.
    registry.finalize_deleted("task-alice", "task-alice.mp3")

    # Then: tombstone очищен, поэтому список удалённых задач не растёт бесконечно.
    assert load_json(str(state.deleted_tasks_path), []) == []


def test_startup_tombstone_cleanup_prevents_deleted_task_restore(web_state):
    upload_dir, results_dir = web_state
    save_json_atomic(str(state.tasks_index_path), {"task-alice": _task("task-alice", "alice", "processing")})
    save_json_atomic(str(state.deleted_tasks_path), ["task-alice"])
    (upload_dir / "task-alice_task-alice.mp3").write_bytes(b"alice")
    (results_dir / "task-alice").mkdir()

    # When: сервер стартует после падения между delete-all и выходом worker.
    registry.restore()

    # Then: tombstone удаляет файлы и не даёт задаче вернуться из старого индекса.
    assert "task-alice" not in registry.tasks
    assert load_json(str(state.tasks_index_path), {}) == {}
    assert load_json(str(state.deleted_tasks_path), []) == []
    assert not (upload_dir / "task-alice_task-alice.mp3").exists()
    assert not (results_dir / "task-alice").exists()


@pytest.mark.skipif(not _HAS_CLIENT, reason="нужен fastapi TestClient")
def test_health_includes_asr_and_runtime(web_state, monkeypatch):
    class _FakeModelLoader:
        device = "cpu"
        requested_backend = "pytorch"
        requested_model = "v3_e2e_rnnt"
        requested_provider = "auto"

        def load_model(self, logger=None):
            return True

        def is_loaded(self):
            return True

        def diagnostics(self):
            return {
                "requested_backend": "pytorch",
                "active_backend": "pytorch",
                "fallback_reason": None,
                "model": "e2e_rnnt",
                "device": "cpu",
                "repo": None,
                "cache_root": None,
                "loader_loaded": True,
                "error": None,
            }

    monkeypatch.setattr(state, "loader_factory", _FakeModelLoader)
    monkeypatch.setattr(state, "hf_token", "")

    with TestClient(web_app.app) as client:
        response = client.get("/health")
        assert response.status_code == 200
        payload = response.json()
        assert payload["asr"]["requested_backend"] == "pytorch"
        assert payload["asr"]["active_backend"] == "pytorch"
        assert payload["runtime"]["platform"]
        assert payload["runtime"]["machine"]

        options = asyncio.run(transcribe_routes.get_asr_options(user="test-user"))
        assert set(options["backends"]) == set(
            transcription_service.available_asr_backends()
        )
        assert options["defaults"]["asr_backend"] == "pytorch"
        assert options["diarization_default"] == DIARIZATION_BACKEND
        monkeypatch.setattr(transcribe_routes, "DIARIZATION_BACKEND", "onnx")
        options = asyncio.run(transcribe_routes.get_asr_options(user="test-user"))
        assert options["diarization_default"] == "onnx"


def test_llm_tools_endpoint_returns_registry_and_statuses(monkeypatch):
    from src.services import cli_tools

    fake = [cli_tools.ToolStatus("omp", "oh-my-pi", "found", "/x/omp", "18.2.5", None, "brew …")]
    captured = {}

    def fake_scan(overrides=None, *, fresh=False):
        captured["fresh"] = fresh
        return fake

    monkeypatch.setattr(cli_tools, "scan", fake_scan)

    payload = asyncio.run(llm_routes.llm_tools(fresh=True, user="test-user"))

    assert payload["providers"] == cli_tools.canonical_provider_names()
    assert "oh-my-pi" in payload["providers"]
    assert payload["tools"] == [fake[0].to_dict()]
    assert captured["fresh"] is True


def test_llm_tool_check_endpoint(monkeypatch, tmp_path):
    from src.services import cli_tools

    # Путь для проверки берётся из настроек сервера — изолируем их от настроек разработчика
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path))
    monkeypatch.setattr(cli_tools, "scan", lambda overrides=None, *, fresh=False: [])
    monkeypatch.setattr(
        cli_tools, "resolve_tool",
        lambda spec, override=None: cli_tools.ToolStatus(spec.id, spec.name, "missing", None, None, None, spec.install_hint),
    )
    payload = asyncio.run(llm_routes.llm_tool_check(provider="Pi", path="", user="test-user"))
    assert payload["tool"]["status"] == "missing"

    with pytest.raises(HTTPException) as exc:
        asyncio.run(llm_routes.llm_tool_check(provider="Nope", path="", user="test-user"))
    assert exc.value.status_code == 400
