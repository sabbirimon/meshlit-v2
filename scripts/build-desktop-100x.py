#!/usr/bin/env python3
"""Build the Zig 100x engine as a desktop shared library.

The desktop host calls the engine over JNI. The engine's rules live
in Zig, so the rules stay in one place and the host does not
re-implement any of them.

The library is written into the desktop app's resources folder and a
checksum manifest is written beside it. The host verifies the
checksum before it calls anything, so a tampered or half-written
library is a refusal rather than a run.

The Zig toolchain comes from $ZIG, from the repository's
`.toolchains/` directory, or from $PATH.

Usage:
    python3 scripts/build-desktop-100x.py
    python3 scripts/build-desktop-100x.py --output desktopApp/build/local-resources/local
    python3 scripts/build-desktop-100x.py --debug
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / "100x-engine"

# The manifest the host reads. It names the library and its checksum,
# so the host checks the bytes it is about to load.
MANIFEST_NAME = "100x-engine.json"

# The library name, without the platform's prefix or suffix. The
# host maps it with `System.mapLibraryName`, the same way the HyperL
# library is found.
LIBRARY_STEM = "meshlit_100x"


def find_zig(explicit: Path | None) -> Path:
    """The Zig toolchain: --zig, then $ZIG, then .toolchains/, then $PATH."""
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
        f"{toolchains}/."
    )


def library_name() -> str:
    """The platform's name for the shared library."""
    if sys.platform == "darwin":
        return f"lib{LIBRARY_STEM}.dylib"
    if sys.platform == "win32":
        return f"{LIBRARY_STEM}.dll"
    return f"lib{LIBRARY_STEM}.so"


def build(zig: Path, output: Path, debug: bool) -> Path:
    """Builds the shared library and writes it into `output`."""
    output.mkdir(parents=True, exist_ok=True)
    library = output / library_name()
    if library.exists():
        library.unlink()

    optimize = "Debug" if debug else "ReleaseFast"
    command = [
        str(zig),
        "build",
        f"-Doptimize={optimize}",
        "--prefix",
        str(output / ".staging"),
    ]
    print("Building the 100x engine shared library...")
    subprocess.run(command, check=True, cwd=ENGINE)

    # The staging prefix keeps the build's other artefacts out of the
    # resources folder: only the library the host loads is copied.
    built = output / ".staging" / "lib" / library_name()
    if not built.is_file():
        raise SystemExit(f"The build did not produce {built}")
    shutil.copy2(built, library)
    shutil.rmtree(output / ".staging", ignore_errors=True)
    return library


def write_manifest(output: Path, library: Path) -> Path:
    """Writes the checksum manifest the host verifies."""
    digest = hashlib.sha256(library.read_bytes()).hexdigest()
    manifest = {
        "library": library.name,
        "sha256": digest,
        "bytes": library.stat().st_size,
        "runtime": "hundredx/1.0.0",
        "scope": "The 100x engine's rules. No browser, no shell, no network.",
    }
    path = output / MANIFEST_NAME
    path.write_text(json.dumps(manifest, indent=2) + "\n")
    return path


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zig", type=Path, help="Path to the zig executable")
    parser.add_argument(
        "--output",
        type=Path,
        default=ROOT / "desktopApp/build/local-resources/local",
        help="Where the library and its manifest are written",
    )
    parser.add_argument("--debug", action="store_true", help="Build the debug variant")
    args = parser.parse_args()

    zig = find_zig(args.zig)
    print("zig:", zig)
    library = build(zig, args.output, args.debug)
    manifest = write_manifest(args.output, library)
    print("Built", library)
    print("Wrote", manifest)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
