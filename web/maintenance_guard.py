"""При смене контейнера хост на короткое время закрывает приём новых заданий."""
import os
import time
from pathlib import Path

from starlette.responses import JSONResponse

# В Compose /tmp — собственный tmpfs контейнера. После замены флага уже нет.
marker = Path("/tmp/gigaam-updating") if os.getenv("GIGAAM_UPDATE_GUARD") == "1" else None
active = 0


def draining() -> bool:
    if marker is not None:
        try:
            # При прерванном обновлении снова принимаем задания без участия оператора.
            return 0 <= time.time() - marker.stat().st_mtime < 300
        except FileNotFoundError:
            pass
    return False


class UpdateGuard:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        global active
        if scope["type"] != "http" or scope["method"] not in {"POST", "PUT", "PATCH", "DELETE"}:
            return await self.app(scope, receive, send)

        if draining():
            return await JSONResponse({"detail": "Server update in progress"}, status_code=503,
                                      headers={"Retry-After": "30"})(scope, receive, send)
        # В образе один процесс uvicorn. Считаем и загрузки тела, и вызовы LLM/MCP.
        active += 1
        try:
            return await self.app(scope, receive, send)
        finally:
            active -= 1
