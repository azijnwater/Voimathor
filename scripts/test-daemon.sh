#!/usr/bin/env bash
# Builds the panel daemon's own tests for this machine and runs them (app/src/test/cpp). They need Linux, so
# scripts/build.sh calls this next to a full test run on the Windows desktop, where DaemonNativeTest has to skip them.
# The compiled binary is cached on disk by source and toolchain hash so unchanged C++ sources do not recompile every run.
set -euo pipefail
REPO=$(git -C "$(dirname "$0")/.." rev-parse --show-toplevel)
NDK=$(sed -n 's/^ *ndkVersion = "\(.*\)"/\1/p' "$REPO/app/build.gradle.kts")
CLANG=${ANDROID_HOME:-$HOME/tools/android-sdk}/ndk/$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android33-clang++
CACHE_DIR=${XDG_CACHE_HOME:-$HOME/.cache}/voimathor/daemon-test
mkdir -p "$CACHE_DIR"

# Paths relative to the checkout, so worktrees with the same sources share one binary. This script counts: it has the flags.
KEY=$({
  printf '%s\n' "$CLANG"
  cd "$REPO"
  { echo scripts/test-daemon.sh
    LC_ALL=C find app/src/main/cpp app/src/test/cpp -maxdepth 1 -type f \( -name '*.cpp' -o -name '*.h' \) | sort
  } | xargs sha256sum
} | sha256sum | awk '{print $1}')
BIN="$CACHE_DIR/$KEY"

if [[ ! -x "$BIN" ]]; then
  TMP="$CACHE_DIR/.tmp.$$"
  trap 'rm -f "$TMP"' EXIT
  "$CLANG" -std=c++17 -static -fno-exceptions -fno-rtti -w -o "$TMP" "$REPO/app/src/test/cpp/voima_panel_daemon_test.cpp"
  mv -f "$TMP" "$BIN"
  # Another checkout's run may be about to start its own binary, so only old ones go.
  find "$CACHE_DIR" -maxdepth 1 -type f ! -name "$KEY" -mmin +1440 -delete 2>/dev/null || true
fi
touch "$BIN"
timeout 120 "$BIN"
