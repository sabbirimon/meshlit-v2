#!/usr/bin/env python3
"""Open the native Studio chat or an explicitly requested coding workspace."""
import argparse
import hashlib
import os
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", type=Path, default=os.environ.get("MESHLIT_STUDIO_SUITE") or ROOT / "dist/Meshlit-Studio",
                        help="Extracted native suite (default: MESHLIT_STUDIO_SUITE or dist/Meshlit-Studio)")
    mode=parser.add_mutually_exclusive_group()
    mode.add_argument("--workspace", type=Path, help="Open this folder in the coding IDE")
    mode.add_argument("--rollback-update", action="store_true", help="Restore the previous Studio interface and open chat")
    args = parser.parse_args()
    suite = args.suite.expanduser().resolve()
    if sys.platform == "darwin":
        executable = suite / "Meshlit.app/Contents/MacOS/Meshlit"
    else:
        executable = suite / ("Meshlit.exe" if os.name == "nt" else "Meshlit")
    archive = suite / "meshlit-native.vsix"
    marker = suite / "extension.sha256"
    if not all(p.is_file() for p in (executable, archive, marker)):
        parser.error(f"Native Studio suite missing or incomplete at {suite}. Pass --suite /path/to/Meshlit-Studio "
                     "or build with python3 scripts/package-studio-suite.py desktopApp/build/package-resources/common dist --cache archives")
    if marker.read_text().strip() != hashlib.sha256(archive.read_bytes()).hexdigest():
        parser.error("The staged extension differs from extension.sha256. Rebuild or extract the complete native suite.")
    launch = [str(executable)]
    if args.workspace:
        folder = args.workspace.expanduser().resolve()
        if not folder.is_dir():
            parser.error(f"Workspace must be a directory: {folder}")
        launch += ["--workspace", str(folder)]
    elif args.rollback_update:
        launch.append("--rollback-update")
    os.execv(executable, launch)


if __name__ == "__main__":
    main()
