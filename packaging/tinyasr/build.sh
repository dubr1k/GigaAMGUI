#!/usr/bin/env bash
# Тот же сборщик используется на Windows (напрямую через Python).
set -euo pipefail
exec "${PYTHON:-python3}" "$(dirname "$0")/build.py" "$@"
