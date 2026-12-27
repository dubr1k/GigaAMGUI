"""Обслуживание после входа. Установка серверной версии остаётся на хосте."""
import threading
import time

from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException

from src import __version__
from src.services.model_library import ModelLibrary
from src.services.updates import github
from src.services.updates.catalog import Cancelled, Target, UpdateError
from web import auth
from web.state import state

router = APIRouter(prefix="/api/maintenance", dependencies=[Depends(auth.require_auth)])


class ReleaseCache:
    """Общий короткий кэш ограничивает запросы к GitHub из нескольких вкладок."""

    def __init__(self):
        self._lock = threading.Lock()
        self._until = 0.0
        self._value = None

    def get(self):
        with self._lock:
            if time.monotonic() >= self._until:
                try:
                    offer = github.check(Target("source", "any", "any"), __version__)
                except UpdateError:
                    self._value = None
                else:
                    self._value = {"current": __version__, "latest": offer.latest, "available": bool(offer.asset)}
                    if offer.asset and offer.notes.strip():
                        self._value["notes"] = offer.notes
                self._until = time.monotonic() + 60
            if self._value is None:
                raise HTTPException(503, "Release check failed")
            return self._value


class ModelDownloads:
    """Одна загрузка за раз. Статус можно получить после перезагрузки страницы."""

    def __init__(self):
        self._lock = threading.Lock()
        self._cancel = threading.Event()
        self._status = {"state": "idle"}

    def status(self):
        with self._lock:
            return dict(self._status)

    def start(self, key: str, background: BackgroundTasks):
        library = ModelLibrary()
        if key not in library.entries:
            raise HTTPException(404, "Unknown model")
        with self._lock:
            if self._status["state"] in ("running", "cancelling"):
                raise HTTPException(409, "Download in progress")
            self._cancel.clear()
            self._status = {"state": "running", "id": key, "done": 0, "total": 0}
            background.add_task(self._run, library, key)
            return dict(self._status)

    def cancel(self):
        with self._lock:
            if self._status["state"] not in ("running", "cancelling"):
                raise HTTPException(409, "No download in progress")
            self._cancel.set()
            self._status["state"] = "cancelling"
            return dict(self._status)

    def _progress(self, event):
        with self._lock:
            self._status.update(done=event["done"], total=event["total"])

    def _run(self, library, key):
        try:
            library.download(key, self._progress, self._cancel.is_set, state.hf_token)
        except Cancelled:
            result = "cancelled"
        except Exception:
            # Ни URL с временным токеном, ни локальные пути в браузер не отправляем.
            result = "failed"
        else:
            result = "completed"
        with self._lock:
            self._status["state"] = result


releases = ReleaseCache()
downloads = ModelDownloads()


@router.get("/release")
def release():
    return releases.get()


@router.get("/models")
def models():
    listing = ModelLibrary().status()
    public = ("id", "title", "state", "size", "mb", "gated")
    return {"offline": listing["offline"], "recovery": listing["recovery"],
            "models": [{key: row[key] for key in public} for row in listing["models"]]}


@router.post("/models/{model_id}", status_code=202)
def start_download(model_id: str, background: BackgroundTasks):
    return downloads.start(model_id, background)


@router.get("/download")
def download_status():
    return downloads.status()


@router.delete("/download", status_code=202)
def cancel():
    return downloads.cancel()
