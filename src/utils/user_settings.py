"""
Модуль для сохранения пользовательских настроек приложения
"""

import os
import sys
from pathlib import Path

from .atomic_json import load_json, save_json_atomic

# Как в tui/src/settings/desktop_sync.rs: приоритет у настольного клиента,
# для ещё не заданных полей читаем прежний профиль терминала.
_ASR_KEYS = {
    "asr_model": "model",
    "asr_backend": "backend",
    "onnx_provider": "onnx_provider",
    "asr_language": "asr_language",
    "diarization_backend": "diarization_backend",
}


def _settings_object(path: Path) -> dict:
    value = load_json(str(path), {})
    return value if isinstance(value, dict) else {}


def recognition_settings(directory: Path, desktop: dict | None = None) -> dict[str, str]:
    """Только параметры распознавания. Вызывается до загрузки Qt и torch."""
    if desktop is None:
        desktop = _settings_object(directory / "user_settings.json")
    result = {key: desktop[key] for key in _ASR_KEYS if isinstance(desktop.get(key), str) and desktop[key]}
    if len(result) != len(_ASR_KEYS):
        tui = _settings_object(directory / "tui_settings.json")
        for key, name in _ASR_KEYS.items():
            value = tui.get(name)
            if key not in result and isinstance(value, str) and value:
                result[key] = value
    return result


def _default_settings_file() -> str:
    override = os.environ.get("GIGAAM_CONFIG_DIR")
    if override:
        base = Path(override)
    elif sys.platform == "darwin":
        base = Path.home() / "Library" / "Application Support" / "GigaAMTranscriber"
    elif sys.platform == "win32":
        base = Path(os.environ.get("APPDATA") or Path.home() / "AppData" / "Roaming") / "GigaAMTranscriber"
    else:
        base = Path(os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "GigaAMTranscriber"
    base.mkdir(parents=True, exist_ok=True)
    return str(base / "user_settings.json")


class UserSettings:
    """Класс для управления пользовательскими настройками"""

    def __init__(self, settings_file: str | os.PathLike | None = None):
        """
        Инициализация менеджера настроек

        Args:
            settings_file: путь к файлу с настройками
        """
        self.settings_file = str(settings_file) if settings_file is not None else _default_settings_file()
        self.settings: dict = self._load_settings()
        path = Path(self.settings_file)
        if path.name == "user_settings.json":
            self.settings.update(recognition_settings(path.parent, self.settings))
        self._asr_baseline = {key: self.settings.get(key) for key in _ASR_KEYS}

    def _load_settings(self) -> dict:
        """Загрузка настроек из файла (устойчиво к битому JSON)"""
        return _settings_object(Path(self.settings_file))

    def _save_settings(self):
        """Атомарное сохранение настроек в файл"""
        try:
            # При закрытии Qt сохраняет весь экран. Не откатываем изменения,
            # сделанные в TUI или Liquid, если здесь этот выбор не менялся.
            current = {key: self.settings.get(key) for key in _ASR_KEYS}
            disk = self._load_settings()
            merged = self.settings.copy()
            for key, value in current.items():
                if value == self._asr_baseline[key] and key in disk:
                    merged[key] = disk[key]
            save_json_atomic(self.settings_file, merged)
            self._asr_baseline = current
        except OSError as e:
            print(f"Ошибка сохранения настроек: {e}")

    def get_last_output_dir(self) -> str | None:
        """
        Получить последний использованный путь для сохранения

        Returns:
            путь к директории или None, если не сохранен
        """
        path = self.settings.get("last_output_dir", "")
        # Проверяем, что путь существует
        if path and os.path.isdir(path):
            return path
        return None

    def set_last_output_dir(self, path: str):
        """
        Сохранить последний использованный путь для сохранения

        Args:
            path: путь к директории
        """
        if path and os.path.isdir(path):
            self.settings["last_output_dir"] = path
            self._save_settings()

    def get_last_files_dir(self) -> str | None:
        """
        Получить последний использованный путь для выбора файлов

        Returns:
            путь к директории или None, если не сохранен
        """
        path = self.settings.get("last_files_dir", "")
        # Проверяем, что путь существует
        if path and os.path.isdir(path):
            return path
        return None

    def set_last_files_dir(self, path: str):
        """
        Сохранить последний использованный путь для выбора файлов

        Args:
            path: путь к директории
        """
        if path:
            # Если это файл, берем директорию
            if os.path.isfile(path):
                path = os.path.dirname(path)
            elif os.path.isdir(path):
                pass
            else:
                return

            self.settings["last_files_dir"] = path
            self._save_settings()

    def get_value(self, key: str, default=None):
        """Вернуть произвольную настройку."""
        return self.settings.get(key, default)

    def set_value(self, key: str, value):
        """Сохранить произвольную настройку."""
        self.settings[key] = value
        self._save_settings()
