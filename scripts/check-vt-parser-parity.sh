#!/usr/bin/env bash
# Check that the Zig VT parser produces byte-identical output to the
# C++ parser it replaces.
#
# The Android build ships the Zig implementation. This harness keeps
# the two honest: it compiles both into one host binary and compares
# their action buffers over a set of hand-written cases plus a
# pseudo-random soak.
#
# Usage:
#   scripts/check-vt-parser-parity.sh
#
# The Zig toolchain is taken from $ZIG, or from .toolchains/ in the
# repository root, or from $PATH.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
zig="${ZIG:-}"

if [[ -z "$zig" ]]; then
    for candidate in "$root"/.toolchains/zig-*/zig "$root"/.toolchains/zig; do
        if [[ -x "$candidate" ]]; then zig="$candidate"; break; fi
    done
fi
if [[ -z "$zig" ]] && command -v zig >/dev/null 2>&1; then
    zig="$(command -v zig)"
fi
if [[ -z "$zig" ]]; then
    echo "zig not found. Install it, or set ZIG=/path/to/zig." >&2
    exit 1
fi

cpp_dir="$root/core-terminal/src/main/cpp"
zig_dir="$root/core-terminal/src/main/zig"
out="$root/build/vt-parity"
mkdir -p "$out"

echo "Using zig: $zig"
"$zig" version

# The Zig side is built as a static library with a C ABI, so it can
# link into the same host binary as the C++ parser.
"$zig" build-lib \
    -O ReleaseFast \
    -femit-bin="$out/libvt_zig.a" \
    -lc \
    "$zig_dir/vt_zig_abi.zig"

clang++ -std=c++17 -O2 -I"$cpp_dir" \
    "$zig_dir/vt_parser_diff.cpp" \
    "$cpp_dir/vt_parser.cpp" \
    "$out/libvt_zig.a" \
    -o "$out/vt_parity"

"$out/vt_parity"
