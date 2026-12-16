"""Публичный ключ для проверки релизов в desktop и Liquid worker."""
from PyInstaller.utils.hooks import collect_data_files

# macOS не допускает каталога Resources/src даже для одного файла данных.
datas = [(source, "_gigaam_updates")
         for source, _ in collect_data_files("src.services.updates", includes=["keys/release.pem"])]
if not datas:
    raise RuntimeError("Missing GigaAM release public key")
