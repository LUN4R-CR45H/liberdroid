#!/bin/bash
# Copyright (C) 2026 LiberDroid contributors
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Boot a LiberNT ARM64 image with a host qemu-system-aarch64 using the exact
# arguments the app uses, then run the VNC integration test against it.
# Requires: qemu-system-aarch64, and `scripts/bundle-qemu.py` run once (for the
# EDK2 firmware and keymaps in app/src/main/assets/qemu).
#
# Usage: scripts/qemu-boot-test.sh /path/to/LiberNT.img
set -euo pipefail

IMG="${1:-}"
if [ -z "$IMG" ] || [ ! -f "$IMG" ]; then
    echo "usage: $0 /path/to/LiberNT.img" >&2
    exit 2
fi

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
QEMU="${QEMU:-qemu-system-aarch64}"
DATA="$ROOT/app/src/main/assets/qemu"
if [ ! -f "$DATA/edk2-aarch64-code.fd" ]; then
    echo "missing $DATA/edk2-aarch64-code.fd; run scripts/bundle-qemu.py first" >&2
    exit 2
fi
DISPLAY_NUM="${DISPLAY_NUM:-33}"
PORT=$((5900 + DISPLAY_NUM))

"$QEMU" \
    -M virt,gic-version=3 -cpu max -smp 2 -m 2048 \
    -bios "$DATA/edk2-aarch64-code.fd" \
    -drive "file=$IMG,format=raw,if=none,id=hd0" -device virtio-blk-pci,drive=hd0 \
    -device ramfb \
    -netdev user,id=n0 -device virtio-net-pci,netdev=n0 \
    -device qemu-xhci -device usb-kbd -device usb-tablet \
    -display none -vnc "127.0.0.1:$DISPLAY_NUM" \
    -monitor none -serial none \
    -L "$DATA" &
QPID=$!
trap 'kill "$QPID" 2>/dev/null || true' EXIT

for _ in $(seq 1 100); do
    if timeout 1 bash -c "exec 3<>/dev/tcp/127.0.0.1/$PORT" 2>/dev/null; then
        break
    fi
    sleep 0.2
done

cd "$ROOT"
VNC_PORT="$PORT" ./gradlew --no-daemon testDebugUnitTest --tests sh.liberdroid.app.VncIntegrationTest
