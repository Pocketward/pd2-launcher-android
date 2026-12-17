#!/usr/bin/env bash
# Cross-builds the launcher's X input relay against the staged sysroot and installs it as
# usr/bin/x-input-relay. It delivers touch and keyboard input through XTEST, synchronizes the
# clipboard, and observes the windows considered for direct presentation. relocate.sh sets its
# interpreter like every other ELF; libXtst, libXext, libXfixes and libX11 come from packages.txt.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=config.sh
. "$here/config.sh"

if [[ "${PD2_USERLAND_IN_CONTAINER:-}" != 1 ]]; then
    run_in_base build-relay.sh "$@"
    exit
fi

work=/cache/work
sysroot="$work/sysroot"
[[ -f "$sysroot/usr/include/X11/extensions/XTest.h" ]] || { echo "no libXtst headers in the sysroot: run fetch-debian.sh first" >&2; exit 1; }
out="$work/relay-build"
rm -rf "$out" && mkdir -p "$out"
aarch64-linux-gnu-gcc --sysroot="$sysroot" -O2 -Wall -Wextra -Werror \
    -o "$out/x-input-relay" "$here/x-input-relay.c" -lXtst -lXfixes -lXext -lX11
aarch64-linux-gnu-strip "$out/x-input-relay"
install -D -m 0755 "$out/x-input-relay" "$work/staging/usr/bin/x-input-relay"
echo "x-input-relay installed into staging"
