#!/usr/bin/env bash
# Entry point behind ~/.local/bin/gigaam. Lives in the repository so that
# `gigaam --update` refreshes it together with the TUI.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: gigaam [--data-dir PATH]        launch the terminal UI
       gigaam transcribe FILE... [options]
                                       transcribe files without the UI (scripts, agents)
       gigaam llm FILE... --mode summary [--mode tasks|terms|custom] [options]
                                       summarise transcripts without the UI
       gigaam mcp [--http --host H --port N] [--config-dir DIR]
                                       MCP server for agents: stdio by default
                                       (claude mcp add gigaam -- gigaam mcp),
                                       --http serves /mcp on 127.0.0.1:8765
       gigaam --help                   full option list of transcribe / llm
       gigaam --check-update           check GitHub Releases
       gigaam --update [--ref vX.Y.Z]  install a signed release in this TUI
       gigaam --update-mode MODE       manual, notify, or install on interactive launch
       gigaam --download-update        save the verified source archive
       gigaam --models                 list local weights and available models
       gigaam --model-dir PATH         select the shared model directory
       gigaam --download-model ID      fetch a model listed by --models
       gigaam --licenses               show model credits, license terms and source links
       gigaam --install-skill          (re)install the agent skills (gigaam, gigaam-mcp) into
                                       ~/.claude, ~/.codex, ~/.agents
       gigaam --version                show the TUI version and installed revision
EOF
}

# --help must work even without an installation (no GIGAAM_TUI_PREFIX), so it
# is handled before the prefix check below; with an installation the binary
# appends the transcribe / llm option list (minus its own first "Usage" lines,
# which repeat the ones above).
case "${1:-}" in
  --help|-h)
    usage
    binary="${GIGAAM_TUI_PREFIX:-}/repo/tui/target/release/gigaam-tui"
    if [[ -n "${GIGAAM_TUI_PREFIX:-}" && -x "$binary" ]]; then
      echo
      "$binary" --help | sed -n '/^transcribe options/,$p'
    fi
    exit 0 ;;
esac

PREFIX="${GIGAAM_TUI_PREFIX:-}"
if [[ -z "$PREFIX" ]]; then
  echo "GIGAAM_TUI_PREFIX is not set; reinstall with scripts/install_tui.sh" >&2
  exit 2
fi
REPO_DIR="$PREFIX/repo"
VENV="$REPO_DIR/.venv"
export GIGAAM_SOURCE_MANAGER=shell
export PYTHONUTF8=1

case "${1:-}" in
  --version)
    # Prefer the exact release tag; a shallow checkout cannot count commits
    # since an older tag, so fall back to the plain hash rather than "unknown".
    revision="$(git -C "$REPO_DIR" describe --tags --exact-match 2>/dev/null \
      || git -C "$REPO_DIR" describe --tags --always 2>/dev/null \
      || echo unknown)"
    version=""
    if [[ -f "$REPO_DIR/tui/Cargo.toml" ]]; then
      version="$(sed -n 's/^version = "\([^"]*\)"/\1/p' "$REPO_DIR/tui/Cargo.toml" | head -n1)"
    fi
    if [[ -n "$version" ]]; then
      echo "gigaam-tui $version ($revision; $REPO_DIR)"
    else
      echo "gigaam-tui $revision ($REPO_DIR)"
    fi
    exit 0 ;;
  --update|--check-update|--download-update|--update-mode|--models|--model-dir|--download-model)
    if [[ "$1" == "--update" && -n "${GIGAAM_INSTALLER:-}" ]]; then
      shift
      exec bash "$GIGAAM_INSTALLER" --prefix "$PREFIX" "$@"
    fi
    if [[ "$1" == "--model-dir" && $# -ge 2 && "$2" != /* ]]; then
      set -- --model-dir "$PWD/$2" "${@:3}"
    fi
    cd "$REPO_DIR"
    exec "$VENV/bin/python" -m src.services.updates.source "$@" ;;
  --install-skill)
    # Two skills: `gigaam` teaches the headless CLI, `gigaam-mcp` the MCP server
    # (also useful on machines without a local install). Only into skill
    # directories that already exist.
    installed=0
    for name in gigaam gigaam-mcp; do
      skill="$REPO_DIR/skills/$name/SKILL.md"
      if [[ ! -f "$skill" ]]; then
        echo "Skill file not found: $skill (run gigaam --update to refresh the checkout)" >&2
        exit 1
      fi
      for target in "$HOME/.claude/skills" "$HOME/.codex/skills" "$HOME/.agents/skills"; do
        [[ -d "$target" ]] || continue
        mkdir -p "$target/$name" && cp "$skill" "$target/$name/SKILL.md" \
          && echo "Installed skill: $target/$name/SKILL.md" && installed=$((installed + 1))
      done
    done
    [[ $installed -gt 0 ]] || echo "No agent skill directories found (~/.claude/skills, ~/.codex/skills, ~/.agents/skills)." >&2
    exit 0 ;;
  mcp)
    # stdio MCP server (or --http): stdout belongs to the protocol, so the
    # Python module keeps its own logs on stderr. Run from the repo so that
    # `src.*` imports and the relative UPLOAD_DIR / API_KEYS_FILE resolve.
    shift
    cd "$REPO_DIR"
    exec "$VENV/bin/python" -m src.mcp_server "$@" ;;
esac

# Не проверяем сеть при обработке файлов, запуске MCP, помощи и скриптов.
if [[ $# -eq 0 && -t 0 && -t 1 ]]; then
  (cd "$REPO_DIR" && "$VENV/bin/python" -m src.services.updates.source --startup --startup-mode install) || true
fi
export GIGAAM_PROJECT_ROOT="$REPO_DIR"
export GIGAAM_PYTHON="$VENV/bin/python"
exec "$REPO_DIR/tui/target/release/gigaam-tui" "$@"
