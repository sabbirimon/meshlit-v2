#!/usr/bin/env python3
"""Build the Zig VT parser as an Android shared library for every ABI.

The Kotlin side loads `libvt_native.so` and calls the JNI entry points
in `vt_dispatch.zig`. The action-buffer ABI is identical to the C++
implementation it replaces, so the Kotlin decoder does not change.

Usage:
    python3 scripts/build-vt-native.py --ndk ~/Library/Android/sdk/ndk/28.2.13676358
    python3 scripts/build-vt-native.py --abi arm64-v8a --output core-terminal/build/vt

The Zig toolchain is taken from $ZIG, from the repository's
`.toolchains/` directory, or from $PATH.
"""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

# The Android ABIs the app ships, mapped to the Zig target triple.
#
# Zig 0.17 names the 32-bit Android ABI `androideabi`, and the API
# level is set with `-D__ANDROID_API__` rather than a target suffix,
# so the triples carry no version.
ABIS = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "arm-linux-androideabi",
    "x86_64": "x86_64-linux-android",
    "x86": "x86-linux-android",
}

# The NDK's clang driver for each ABI. The driver is named after the
# Linux architecture, so the 32-bit ARM build uses the `armv7a` driver
# rather than the `arm` one.
CLANG_TRIPLE = {
    "arm64-v8a": "aarch64",
    "armeabi-v7a": "armv7a",
    "x86_64": "x86_64",
    "x86": "i686",
}

# The Android API level the project targets (minSdk 24).
ANDROID_API = 24


def find_zig(explicit: str | None) -> Path:
    if explicit:
        candidate = Path(explicit)
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return candidate
        raise SystemExit(f"--zig does not point at an executable: {candidate}")

    env = os.environ.get("ZIG")
    if env:
        candidate = Path(env)
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return candidate

    toolchains = ROOT / ".toolchains"
    if toolchains.is_dir():
        for candidate in sorted(toolchains.glob("zig-*/zig")) + sorted(toolchains.glob("zig")):
            if candidate.is_file() and os.access(candidate, os.X_OK):
                return candidate

    found = shutil.which("zig")
    if found:
        return Path(found)

    raise SystemExit(
        "No Zig toolchain found. Install Zig, set $ZIG, or put it in "
        f"{toolchains}/. The C++ parser is used when Zig is absent, so this "
        "is only needed to build the Zig variant."
    )


def find_ndk(explicit: Path | None) -> Path:
    if explicit:
        if not explicit.is_dir():
            raise SystemExit(f"--ndk does not exist: {explicit}")
        return explicit

    env = os.environ.get("ANDROID_NDK_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    if env and Path(env).is_dir():
        return Path(env)

    sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    ndk_dir = sdk / "ndk"
    if ndk_dir.is_dir():
        versions = sorted((p for p in ndk_dir.iterdir() if p.is_dir()), reverse=True)
        if versions:
            return versions[0]

    raise SystemExit("No Android NDK found. Pass --ndk or set $ANDROID_NDK_HOME.")


def jni_include(ndk: Path) -> Path:
    """The NDK's jni.h for the host platform."""
    prebuilt = ndk / "toolchains/llvm/prebuilt"
    for host in sorted(prebuilt.iterdir(), reverse=True):
        header = host / "sysroot/usr/include/jni.h"
        if header.is_file():
            return header.parent
    raise SystemExit(f"No jni.h under {prebuilt}.")


def build_abi(zig: Path, ndk: Path, abi: str, output: Path, release: bool) -> None:
    target = ABIS[abi]
    output.mkdir(parents=True, exist_ok=True)
    so_path = output / f"{abi}/libvt_native.so"
    so_path.parent.mkdir(parents=True, exist_ok=True)

    host = next((ndk / "toolchains/llvm/prebuilt").iterdir())
    sysroot = host / "sysroot"
    obj_path = output / f"{abi}/vt_dispatch.o"

    # Step one: Zig compiles its own source to a relocatable object.
    #
    # Zig does not ship an Android libc, so it cannot link a shared
    # object for Android by itself. Compiling to an object and letting
    # the NDK's linker do the final step keeps the Android libc, the
    # API level and the packaging rules in one place — the NDK's —
    # which is what the rest of the app's native code uses.
    compile_command = [
        str(zig),
        "build-obj",
        "-target",
        target,
        "-O",
        "ReleaseFast" if release else "Debug",
        f"-D__ANDROID_API__={ANDROID_API}",
        # Position-independent code: the object is linked into a
        # shared library, and the 32-bit ARM linker rejects absolute
        # relocations otherwise.
        "-fPIC",
        f"-femit-bin={obj_path}",
        str(ROOT / "core-terminal/src/main/zig/vt_dispatch.zig"),
    ]
    print("Compiling", abi, "->", obj_path)
    subprocess.run(compile_command, check=True, cwd=ROOT)

    # Step two: the NDK's clang links the object into the shared
    # library the JNI loader opens by name.
    clang = host / "bin" / f"{CLANG_TRIPLE[abi]}-linux-android{ANDROID_API}-clang"
    if not clang.is_file():
        candidates = sorted((host / "bin").glob(f"{CLANG_TRIPLE[abi]}-linux-android*-clang"))
        if not candidates:
            raise SystemExit(f"No Android clang for {abi} under {host / 'bin'}")
        clang = candidates[0]

    link_command = [
        str(clang),
        "-shared",
        "-fPIC",
        "-O2",
        "-fvisibility=hidden",
        "-o",
        str(so_path),
        str(obj_path),
    ]
    print("Linking", abi, "->", so_path)
    subprocess.run(link_command, check=True, cwd=ROOT)

    # The Zig library is already stripped of debug info in ReleaseFast,
    # but the NDK strip tool also trims the symbol table to what the
    # JNI loader needs.
    strip = next(
        (ndk / "toolchains/llvm/prebuilt").glob("*/bin/llvm-strip"),
        None,
    )
    if strip is not None:
        subprocess.run([str(strip), "--strip-unneeded", str(so_path)], check=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zig", type=Path, help="Path to the zig executable")
    parser.add_argument("--ndk", type=Path, help="Path to the Android NDK")
    parser.add_argument("--abi", action="append", choices=sorted(ABIS), help="ABI to build (repeatable)")
    parser.add_argument(
        "--output",
        type=Path,
        default=ROOT / "core-terminal/build/vt",
        help="Where the per-ABI libraries are written",
    )
    parser.add_argument("--debug", action="store_true", help="Build the debug variant")
    args = parser.parse_args()

    zig = find_zig(args.zig)
    ndk = find_ndk(args.ndk)
    abis = args.abi or list(ABIS)

    print("zig:", zig)
    print("ndk:", ndk)
    for abi in abis:
        build_abi(zig, ndk, abi, args.output, release=not args.debug)
    print("Done:", args.output)
    return 0


if __name__ == "__main__":
    sys.exit(main())
