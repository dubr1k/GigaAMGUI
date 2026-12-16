class GigaamTui < Formula
  desc "Terminal UI for GigaAM speech transcription"
  homepage "https://github.com/dubr1k/GigaAMGUI"
  head "https://github.com/dubr1k/GigaAMGUI.git", branch: "main"

  depends_on "rust" => :build
  depends_on "python@3.12"
  depends_on "ffmpeg"

  def install
    system "cargo", "build", "--release", "--locked", "--manifest-path", "tui/Cargo.toml"

    system Formula["python@3.12"].opt_bin/"python3", "packaging/tinyasr/build.py"

    (libexec/"build/tinyasr").mkpath
    (libexec/"build/tinyasr").install "build/tinyasr/native"
    libexec.install "LICENSE", "licenses"
    (libexec/"licenses/tinyasr").mkpath
    (libexec/"licenses/tinyasr").install "packaging/tinyasr/build.py"

    libexec.install "src", "requirements-tui.txt", "bin"
    libexec.install "tui/target/release/gigaam-tui"

    # The worker stays isolated from Homebrew's Python packages. It is installed
    # from the main repository, so TUI never needs a separately published binary.
    venv = libexec/"venv"
    system Formula["python@3.12"].opt_bin/"python3", "-m", "venv", venv
    system venv/"bin/pip", "install", "--upgrade", "pip", "setuptools<81", "wheel"
    system venv/"bin/pip", "install", "-r", libexec/"requirements-tui.txt"
    system venv/"bin/pip", "install", "--no-build-isolation",
      "-e", "git+https://github.com/salute-developers/GigaAM.git@559d88d6b72541412743929f633a6ae7c9950b85#egg=gigaam"

    (bin/"gigaam").write_env_script libexec/"gigaam-tui",
      GIGAAM_PROJECT_ROOT: libexec,
      GIGAAM_SOURCE_MANAGER: "brew",
      GIGAAM_PYTHON: venv/"bin/python"
  end

  test do
    assert_predicate bin/"gigaam", :exist?
  end
end
