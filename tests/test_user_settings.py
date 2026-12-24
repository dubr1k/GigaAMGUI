"""Тесты пользовательских настроек (Phase 4.1)."""

import json

from src.utils.user_settings import UserSettings


def test_model_choice_survives_another_open_clients_unrelated_save(tmp_path):
    main = tmp_path / "user_settings.json"
    (tmp_path / "tui_settings.json").write_text('{"model":"v4_rnnt","backend":"onnx","llm_api_key":"private"}')
    settings = UserSettings(main)
    assert settings.get_value("asr_model") == "v4_rnnt"
    assert settings.get_value("asr_backend") == "onnx"
    assert "llm_api_key" not in settings.settings
    main.write_text('{"asr_model":"multilingual_ctc"}')
    settings.set_value("theme", "dark")
    settings.set_value("asr_model", "v4_rnnt")
    assert json.loads(main.read_text())["asr_model"] == "multilingual_ctc"
    settings.set_value("asr_model", "tinyasr-en-ru-uk")
    assert UserSettings(main).get_value("asr_model") == "tinyasr-en-ru-uk"


def test_output_dir_roundtrip(tmp_path):
    f = str(tmp_path / "settings.json")
    s = UserSettings(settings_file=f)
    s.set_last_output_dir(str(tmp_path))
    # Новый экземпляр читает с диска
    s2 = UserSettings(settings_file=f)
    assert s2.get_last_output_dir() == str(tmp_path)


def test_get_returns_none_for_missing_dir(tmp_path):
    f = str(tmp_path / "settings.json")
    s = UserSettings(settings_file=f)
    s.set_last_output_dir(str(tmp_path / "does_not_exist"))
    # Несуществующая директория не должна возвращаться
    assert s.get_last_output_dir() is None


def test_corrupt_settings_recovers(tmp_path):
    f = tmp_path / "settings.json"
    f.write_text("{ broken", encoding="utf-8")
    s = UserSettings(settings_file=str(f))
    assert s.settings == {}


def test_set_last_files_dir_from_file_path(tmp_path):
    f = str(tmp_path / "settings.json")
    media = tmp_path / "audio.mp3"
    media.write_bytes(b"x")
    s = UserSettings(settings_file=f)
    s.set_last_files_dir(str(media))
    # Должна сохраниться директория файла, а не сам файл
    assert s.get_last_files_dir() == str(tmp_path)
