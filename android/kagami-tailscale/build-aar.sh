#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="$SCRIPT_DIR/../app/libs"
mkdir -p "$OUT_DIR"

ABI_MODE="${1:-arm64-v8a}"
if [ "$ABI_MODE" = "all" ]; then
    TARGETS="android/arm64,android/arm"
else
    TARGETS="android/arm64"
fi

export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export PATH="$HOME/go/bin:$(go env GOPATH)/bin:$PATH"

cd "$SCRIPT_DIR"
go mod tidy

echo "Building kagamitunnel.aar for targets: $TARGETS"
gomobile bind \
    -v \
    -target="$TARGETS" \
    -androidapi=24 \
    -tags="ts_omit_aws,ts_omit_bird,ts_omit_capture,ts_omit_completion,ts_omit_dbus,ts_omit_debug,ts_omit_debugeventbus,ts_omit_drive,ts_omit_kube,ts_omit_relayserver,ts_omit_serve,ts_omit_ssh,ts_omit_syspolicy,ts_omit_taildrop,ts_omit_tap,ts_omit_tpm,ts_omit_webclient" \
    -ldflags="-s -w" \
    -o "$OUT_DIR/kagamitunnel.aar" \
    .

echo "Generated: $OUT_DIR/kagamitunnel.aar ($(du -h "$OUT_DIR/kagamitunnel.aar" | cut -f1))"
