"""Одна локальная команда на процесс. Не открывает порт и не импортирует Qt и ASR."""
from __future__ import annotations

import json
import os
import sys
from contextlib import redirect_stdout

from src.services.updates.catalog import UpdateError
from src.services.updates.service import run_update


def run_command(product: str, request: dict, emit, *, owner: int, cancelled=lambda: False) -> dict:
    if not isinstance(request, dict) or not isinstance(request.get("command"), str):
        raise UpdateError("Некорректная команда / Invalid request")
    if request["command"].startswith("model_"):
        from src.services.model_library import run_models

        return run_models(request, emit, cancelled=cancelled)
    return run_update(product, request, emit, owner=owner, cancelled=cancelled)


def serve_pipe(connection, request: dict, owner: int) -> None:
    """PyInstaller с windowed на Windows запускается без консоли и стандартных потоков."""
    with connection:
        try:
            result = run_command("desktop", request, connection.send, owner=owner)
            connection.send({"type": "result", "data": result})
        except (UpdateError, OSError, ValueError, KeyError, TypeError) as exc:
            connection.send({"type": "error", "message": str(exc) or "Ошибка / Error"})
        except Exception:
            connection.send({"type": "error", "message": "Сбой операции / Operation failed"})


def main() -> int:
    output = sys.stdout

    def emit(event: dict) -> None:
        print(json.dumps(event, ensure_ascii=False, allow_nan=False), file=output, flush=True)

    try:
        # Зависимости могут печатать служебные сообщения. В stdout — только протокол.
        with redirect_stdout(sys.stderr):
            request = json.loads(sys.stdin.buffer.readline(64 * 1024))
            result = run_command("liquid", request, emit, owner=os.getppid())
        emit({"type": "result", "data": result})
        return 0
    except (UpdateError, OSError, ValueError, KeyError, TypeError) as exc:
        emit({"type": "error", "message": str(exc) or "Ошибка / Error"})
    except Exception:
        emit({"type": "error", "message": "Сбой операции / Operation failed"})
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
