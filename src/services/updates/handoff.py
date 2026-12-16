"""Замена после выхода. Помощник не зависит от Python или файлов запущенной сборки."""
from __future__ import annotations

import os
import re
import subprocess
import sys
from pathlib import Path

STARTUP_TIMEOUT = 180

# Все пути приходят отдельными аргументами. Имя из сети в команду не подставляется.
# Держим прежний экземпляр лишь до первого успешного открытия окна.
_POSIX = r"""
set -eu
dest=$1
stage=$2
owner=$3
bin=$4
sidecar=$5
startup_ticks=$(($6 * 4))
test -d "$stage"
test -e "$stage/new"
cd /
tries=0
while kill -0 "$owner" 2>/dev/null; do
    tries=$((tries+1))
    if [ "$tries" -gt 1200 ]; then rm -r "$stage"; exit 2; fi
    sleep 0.1
done
if [ ! -e "$dest" ] || [ -L "$dest" ] || ! mv "$dest" "$stage/previous"; then
    if [ ! -e "$stage/previous" ]; then rm -r "$stage"; fi
    exit 2
fi
# Для отката уже перемещённых весов не должно требоваться свободное место
# под новый файл. Перенос и восстановление выполняет один процесс.
migrated=0
rollback() {
    unset GIGAAM_UPDATE_STAGE
    if [ -e "$dest" ]; then mv "$dest" "$stage/failed"; fi
    if [ "$migrated" = 1 ]; then
        mv "$sidecar" "$stage/previous/Contents/Resources/models"
    fi
    mv "$stage/previous" "$dest"
    rm -r "$stage"
    PATH="$original_path" "$dest$bin" >/dev/null 2>&1 &
    exit 1
}
if [ -n "$sidecar" ]; then
    if [ -e "$sidecar" ] || [ -L "$sidecar" ]; then rollback; fi
    mv "$stage/previous/Contents/Resources/models" "$sidecar" || rollback
    migrated=1
fi
mv "$stage/new" "$dest" || rollback
export GIGAAM_UPDATE_STAGE="${stage##*/}"
PATH="$original_path" "$dest$bin" >/dev/null 2>&1 &
child=$!
ticks=0
while [ ! -f "$stage/started" ]; do
    kill -0 "$child" 2>/dev/null || break
    ticks=$((ticks+1))
    if [ "$ticks" -gt "$startup_ticks" ]; then
        # Останавливаем только запущенный нами процесс, не открывший окно.
        kill -TERM "$child" 2>/dev/null || break
        remaining=20
        while kill -0 "$child" 2>/dev/null && [ "$remaining" -gt 0 ]; do
            sleep 0.25
            remaining=$((remaining-1))
        done
        if kill -0 "$child" 2>/dev/null; then kill -KILL "$child" 2>/dev/null || true; fi
        wait "$child" 2>/dev/null || true
        rollback
    fi
    sleep 0.25
done
if [ ! -f "$stage/started" ]; then rollback; fi
rm -r "$stage"
"""

_WINDOWS = r"""
$ErrorActionPreference = 'Stop'
$dest = $env:GIGAAM_SWAP_DEST
$stage = $env:GIGAAM_SWAP_DIR
$parentId = [int]$env:GIGAAM_SWAP_PID
$old = Join-Path $stage 'previous.exe'
$new = Join-Path $stage 'new'
$ready = Join-Path $stage 'started'
function Remove-UpdateStage {
    # Удаляем только служебную папку этого запуска, включая скрытые файлы.
    Remove-Item -LiteralPath $stage -Recurse -Force
}
if (Get-Process -Id $parentId -ErrorAction SilentlyContinue) {
    Wait-Process -Id $parentId -Timeout 120 -ErrorAction SilentlyContinue
}
if (Get-Process -Id $parentId -ErrorAction SilentlyContinue) {
    Remove-UpdateStage
    exit 2
}
# У PyInstaller onefile ещё может завершаться родительский загрузчик.
for ($attempt=0; $attempt -lt 100; $attempt++) {
    try { [IO.File]::Move($dest, $old); break } catch { Start-Sleep -Milliseconds 150 }
}
if (-not [IO.File]::Exists($old)) { Remove-UpdateStage; exit 2 }
try {
    [IO.File]::Move($new, $dest)
    $env:GIGAAM_UPDATE_STAGE = [IO.Path]::GetFileName($stage)
    $child = Start-Process -FilePath $dest -PassThru
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while (-not $child.HasExited -and -not [IO.File]::Exists($ready)) {
        if ($timer.Elapsed.TotalSeconds -ge [int]$env:GIGAAM_SWAP_TIMEOUT) {
            # В onefile за загрузчиком PyInstaller остаётся дочернее приложение.
            & "$env:SystemRoot\System32\taskkill.exe" /PID $child.Id /T /F | Out-Null
            if (-not $child.WaitForExit(10000)) { exit 2 }
            throw 'Startup timed out'
        }
        Start-Sleep -Milliseconds 250
    }
    if (-not [IO.File]::Exists($ready)) { throw 'No startup confirmation' }
} catch {
    $env:GIGAAM_UPDATE_STAGE = $null
    if ([IO.File]::Exists($dest)) { [IO.File]::Move($dest, $new) }
    [IO.File]::Move($old, $dest)
    Start-Process -FilePath $dest
    Remove-UpdateStage
    exit 1
}
Remove-UpdateStage
"""


def acknowledge() -> None:
    """Вызывается только после создания главного окна PyQt."""
    token = os.environ.pop("GIGAAM_UPDATE_STAGE", "")
    if not getattr(sys, "frozen", False) or not re.fullmatch(r"\.gigaam-update-[a-zA-Z0-9_-]+", token):
        return
    exe = Path(sys.executable).resolve()
    root = exe.parents[3] if exe.parent.name == "MacOS" and exe.parents[2].suffix == ".app" else exe.parent
    stage = root / token
    if not stage.is_symlink() and (stage / ("previous.exe" if os.name == "nt" else "previous")).exists():
        (stage / "started").touch(exist_ok=False)


def start(destination: Path, stage: Path, owner: int, binary: str = "", sidecar: str = "") -> subprocess.Popen:
    env = os.environ.copy()
    # Запуск следующей версии — отдельная инстанция PyInstaller.
    env["PYINSTALLER_RESET_ENVIRONMENT"] = "1"
    for name in ("GIGAAM_UPDATE_STAGE", "PYTHONHOME", "PYTHONPATH", "DYLD_LIBRARY_PATH", "LD_LIBRARY_PATH"):
        env.pop(name, None)
    if "LD_LIBRARY_PATH_ORIG" in env:
        env["LD_LIBRARY_PATH"] = env["LD_LIBRARY_PATH_ORIG"]

    flags = 0
    if os.name == "nt":
        env.update(GIGAAM_SWAP_DEST=str(destination), GIGAAM_SWAP_DIR=str(stage), GIGAAM_SWAP_PID=str(owner),
                   GIGAAM_SWAP_TIMEOUT=str(STARTUP_TIMEOUT))
        powershell = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"
        args = [str(powershell), "-NoProfile", "-NonInteractive", "-Command", _WINDOWS]
        flags = subprocess.CREATE_NO_WINDOW | subprocess.CREATE_NEW_PROCESS_GROUP
    else:
        env["original_path"] = env.get("PATH", os.defpath)
        env["PATH"] = "/usr/bin:/bin:/usr/sbin:/sbin"
        args = ["/bin/sh", "-c", _POSIX, "gigaam-update", str(destination), str(stage), str(owner),
                binary, sidecar, str(STARTUP_TIMEOUT)]
    return subprocess.Popen(args, cwd=destination.parent, env=env, stdin=subprocess.DEVNULL,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, close_fds=True,
                            start_new_session=os.name != "nt", creationflags=flags)
