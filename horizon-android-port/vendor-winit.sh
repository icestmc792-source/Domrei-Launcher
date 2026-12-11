#!/usr/bin/env bash
# Vendors winit 0.30.13 from the cargo registry and adds `KeyEvent::synthetic`, which Horizon's
# Android HUD uses to feed a real `WindowEvent::KeyboardInput` into the client (see
# winit-synthetic-keyevent.patch). Run from the Horizon checkout before the first Android build:
#
#   bash /path/to/Domrei-Launcher/horizon-android-port/vendor-winit.sh third_party/winit
set -euo pipefail

dest=${1:-third_party/winit}
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cargo_home=${CARGO_HOME:-$HOME/.cargo}

src=$(find "$cargo_home/registry/src" -maxdepth 2 -type d -name 'winit-0.30.13' 2>/dev/null | head -n 1)
if [ -z "$src" ]; then
    echo "winit-0.30.13 is not in $cargo_home/registry/src." >&2
    echo "Run 'cargo fetch' in the Horizon checkout first (or set CARGO_HOME)." >&2
    exit 1
fi

rm -rf "$dest"
mkdir -p "$(dirname "$dest")"
cp -r "$src" "$dest"
patch -d "$dest" -p1 < "$here/winit-synthetic-keyevent.patch"
echo "vendored winit 0.30.13 into $dest"
