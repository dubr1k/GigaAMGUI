#!/usr/bin/env node
"use strict";

const { execFileSync, spawnSync } = require("child_process");
const { existsSync, mkdirSync } = require("fs");
const { homedir, platform } = require("os");
const { join, resolve } = require("path");

const root = process.env.GIGAAM_HOME || join(homedir(), ".local", "share", "gigaam-tui");
const repo = join(root, "repo");
const binary = join(repo, "tui", "target", "release", platform() === "win32" ? "gigaam-tui.exe" : "gigaam-tui");
const isWindows = platform() === "win32";
const python = join(repo, ".venv", isWindows ? "Scripts/python.exe" : "bin/python");
const systemPython = isWindows ? "python" : "python3";

function run(command, args, options = {}) {
  execFileSync(command, args, { stdio: "inherit", ...options });
}

function bootstrap() {
  console.log("Installing GigaAM TUI from source…");
  mkdirSync(root, { recursive: true });
  if (!existsSync(join(repo, ".git"))) {
    run("git", ["clone", "--depth", "1", "https://github.com/dubr1k/GigaAMGUI.git", repo]);
  }
  if (!existsSync(python)) run(systemPython, ["-m", "venv", join(repo, ".venv")]);
  run(python, ["-m", "pip", "install", "--upgrade", "pip", "setuptools<81", "wheel"]);
  run(python, ["-m", "pip", "install", "-r", join(repo, "requirements-tui.txt")]);
  if (platform() === "darwin" && process.arch === "arm64") {
    run(python, ["-m", "pip", "install", "-r", join(repo, "requirements-macos-mlx.txt")]);
  }
  run(python, [join(repo, "packaging/tinyasr/build.py")]);
  run(python, ["-m", "pip", "install", "--no-build-isolation", "-e", "git+https://github.com/salute-developers/GigaAM.git@559d88d6b72541412743929f633a6ae7c9950b85#egg=gigaam"]);
  run("cargo", ["build", "--release", "--locked", "--manifest-path", join(repo, "tui", "Cargo.toml")]);
}

const args = process.argv.slice(2);
if (args[0] === "--rebuild-verified") {
  const head = execFileSync("git", ["-C", repo, "rev-parse", "HEAD"], { encoding: "utf8" }).trim();
  if (head !== process.env.GIGAAM_VERIFIED_COMMIT) process.exit(1);
  bootstrap();
  process.exit(0);
}

const native = join(repo, "build", "tinyasr", "native");
const nativeLibraries = ["tinyasr", "tinylid"].map(name =>
  join(native, isWindows ? name + ".dll" : "lib" + name + (platform() === "darwin" ? ".dylib" : ".so")));
if (!existsSync(binary) || !existsSync(python) || nativeLibraries.some(file => !existsSync(file))) bootstrap();
const env = { ...process.env, GIGAAM_PROJECT_ROOT: repo, GIGAAM_PYTHON: python,
  GIGAAM_SOURCE_MANAGER: "npm", PYTHONUTF8: "1" };
function maintenance(options) {
  return spawnSync(python, ["-m", "src.services.updates.source", ...options], { cwd: repo, stdio: "inherit", env });
}
if (["--update", "--check-update", "--update-mode", "--download-update", "--models",
     "--model-dir", "--download-model"].includes(args[0])) {
  if (args[0] === "--model-dir" && args[1]) args[1] = resolve(args[1]);
  process.exit(maintenance(args).status ?? 1);
}
if (!args.length && process.stdin.isTTY && process.stdout.isTTY) maintenance(["--startup", "--startup-mode", "install"]);
const result = spawnSync(binary, args, { stdio: "inherit", env });
process.exit(result.status ?? 1);
