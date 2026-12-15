"""Диагностика доступа HF-токена к gated-репозиториям pyannote."""

from __future__ import annotations

# Репозитории, нужные пайплайну pyannote/speaker-diarization-3.1.
_DIARIZATION_REQUIRED_REPOS = [
    "pyannote/speaker-diarization-3.1",
    "pyannote/segmentation-3.0",
    "pyannote/wespeaker-voxceleb-resnet34-LM",
]


def diagnose_hf_access(token: str | None) -> str:
    """Дополняет ошибку pyannote проверкой доступа к нужным репозиториям.

    Пробует каждый нужный репозиторий через HfApi и возвращает человекочитаемый
    отчёт: валиден ли токен и к какому именно репозиторию нет доступа и почему
    (не приняты условия / fine-grained токен без доступа к gated-репам / 401 / сеть).
    Никогда не бросает исключение — только возвращает строку.
    """
    if not token:
        return "HF-токен не задан. Укажите read-токен: https://huggingface.co/settings/tokens"

    try:
        from huggingface_hub import HfApi
        from huggingface_hub.utils import (
            GatedRepoError,
            HfHubHTTPError,
            RepositoryNotFoundError,
        )
    except Exception as e:  # noqa: BLE001
        return f"Не удалось выполнить диагностику доступа (huggingface_hub): {type(e).__name__}"

    api = HfApi()
    lines: list[str] = []

    # 1) Валиден ли сам токен.
    try:
        who = api.whoami(token=token)
        name = who.get("name") if isinstance(who, dict) else None
        lines.append(f"Токен валиден (пользователь: {name or '?'}).")
    except Exception as e:  # noqa: BLE001
        code = getattr(getattr(e, "response", None), "status_code", None)
        if code == 401:
            return "Hugging Face отклонил токен (HTTP 401). Проверьте его в https://huggingface.co/settings/tokens"
        if code == 403:
            return "Hugging Face запретил проверку токена (HTTP 403). Проверьте права доступа."
        # A local dependency error can trigger this diagnostic while offline.
        # Network failures do not establish that the credential needs replacing.
        details = type(e).__name__ if code is None else f"HTTP {code}, {type(e).__name__}"
        return (
            f"Не удалось проверить токен Hugging Face ({details}). "
            "Проверьте подключение и режим офлайн. Причина ошибки загрузки указана выше."
        )

    # 2) Доступ к каждому нужному репозиторию.
    for repo in _DIARIZATION_REQUIRED_REPOS:
        try:
            # Hub exposes model_info even when downloading the weights is forbidden.
            api.auth_check(repo, token=token)
            lines.append(f"  OK  {repo}")
        except GatedRepoError:
            lines.append(
                f"  НЕТ {repo}: проверьте условия доступа на "
                f"https://huggingface.co/{repo} и права токена."
            )
        except RepositoryNotFoundError:
            lines.append(
                f"  НЕТ {repo}: репозиторий не виден токену. Проверьте адрес и право чтения этого репозитория."
            )
        except HfHubHTTPError as e:
            code = getattr(getattr(e, "response", None), "status_code", None)
            if code in (401, 403):
                lines.append(
                    f"  НЕТ {repo}: HTTP {code}. Проверьте условия доступа на "
                    f"https://huggingface.co/{repo} и право чтения этого репозитория."
                )
            else:
                reason = f"HTTP {code}" if code is not None else type(e).__name__
                lines.append(f"  Не удалось проверить {repo}: {reason}.")
        except Exception as e:  # noqa: BLE001
            lines.append(f"  Не удалось проверить {repo}: {type(e).__name__}.")

    return "\n".join(lines)
