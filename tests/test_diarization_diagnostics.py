import sys
import types

from src.utils import diarization


# Определены на уровне модуля, а не внутри _install_fake_hf: повторные вызовы
# _install_fake_hf в одном тесте (переустановка sys.modules) должны давать ТЕ ЖЕ
# классы исключений, иначе `except GatedRepoError:` в diagnose_hf_access не
# поймает исключение, поднятое до переустановки (разные объекты класса с
# одинаковым именем не проходят isinstance).
class _FakeGatedRepoError(Exception):
    pass


class _FakeRepositoryNotFoundError(Exception):
    pass


class _FakeHfHubHTTPError(Exception):
    def __init__(self, msg, status=None):
        super().__init__(msg)
        self.response = types.SimpleNamespace(status_code=status)


def _install_fake_hf(monkeypatch, *, whoami=None, whoami_raises=None, info_side=None):
    """Ставит фейковый huggingface_hub с HfApi и utils-исключениями."""
    hub = types.ModuleType("huggingface_hub")
    utils = types.ModuleType("huggingface_hub.utils")

    utils.GatedRepoError = _FakeGatedRepoError
    utils.RepositoryNotFoundError = _FakeRepositoryNotFoundError
    utils.HfHubHTTPError = _FakeHfHubHTTPError

    class HfApi:
        def whoami(self, token=None):
            if whoami_raises:
                raise whoami_raises
            return whoami or {"name": "tester"}

        def model_info(self, repo, token=None):
            # Metadata stays visible even when the weights require approval.
            return {"gated": "auto"}

        def auth_check(self, repo, token=None):
            if info_side:
                info_side(repo)

    hub.HfApi = HfApi
    monkeypatch.setitem(sys.modules, "huggingface_hub", hub)
    monkeypatch.setitem(sys.modules, "huggingface_hub.utils", utils)
    return utils


def test_diagnose_reports_invalid_token(monkeypatch):
    _install_fake_hf(monkeypatch, whoami_raises=_FakeHfHubHTTPError("unauthorized", status=401))
    report = diarization.diagnose_hf_access("tok")
    assert "401" in report and "отклонил" in report


def test_diagnose_cannot_validate_without_connection(monkeypatch):
    for failure in (
        ConnectionError("private-detail"), TimeoutError("private-detail"),
        _FakeHfHubHTTPError("private-detail", status=503),
    ):
        _install_fake_hf(monkeypatch, whoami_raises=failure)
        report = diarization.diagnose_hf_access("private-detail")
        assert "private-detail" not in report
        assert "не удалось проверить" in report.lower()
        assert "невалиден" not in report.lower() and "создайте" not in report.lower()
        assert type(failure).__name__ in report


def test_diagnose_permission_denied_is_not_invalid_token(monkeypatch):
    _install_fake_hf(monkeypatch, whoami_raises=_FakeHfHubHTTPError("denied", status=403))
    report = diarization.diagnose_hf_access("tok")
    assert "403" in report and "прав" in report.lower()
    assert "невалиден" not in report.lower() and "создайте" not in report.lower()


def test_diagnose_reports_gated_repo(monkeypatch):
    utils = _install_fake_hf(monkeypatch)

    def side(repo):
        if repo == "pyannote/segmentation-3.0":
            raise utils.GatedRepoError("gated")

    # Авторизация в Hub не гарантирует доступ к конкретным весам.
    _install_fake_hf(monkeypatch, info_side=side)
    report = diarization.diagnose_hf_access("tok")
    assert "НЕТ pyannote/segmentation-3.0" in report
    assert "OK  pyannote/segmentation-3.0" not in report
    assert "Agree" in report or "условия" in report


def test_diagnose_no_token(monkeypatch):
    assert "не задан" in diarization.diagnose_hf_access(None).lower() or \
           "токен" in diarization.diagnose_hf_access(None).lower()


def test_diagnose_all_ok(monkeypatch):
    _install_fake_hf(monkeypatch)  # auth_check never raises → all OK
    report = diarization.diagnose_hf_access("tok")
    assert report.count("OK") >= 3


def test_diagnose_repo_failures_do_not_expose_details_or_invalidate_login(monkeypatch):
    for failure, status in (
        (ConnectionError("private-detail"), "ConnectionError"),
        (_FakeHfHubHTTPError("private-detail", status=503), "503"),
        (_FakeHfHubHTTPError("private-detail", status=401), "401"),
        (_FakeHfHubHTTPError("private-detail", status=403), "403"),
        (_FakeRepositoryNotFoundError("private-detail"), "не виден"),
    ):
        def fail_one(repo, error=failure):
            if repo.endswith("segmentation-3.0"):
                raise error

        _install_fake_hf(monkeypatch, info_side=fail_one)
        report = diarization.diagnose_hf_access("private-detail")
        assert status in report
        assert report.count("OK  ") == 2
        assert "private-detail" not in report
        assert "недействителен" not in report
        assert "public gated repos" not in report
