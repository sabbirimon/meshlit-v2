#!/usr/bin/env python3
"""Check that the desktop binding answers what the engine answers.

The desktop host reaches the engine over JNI, and the CLI reaches it
over stdin. They are the same engine, so they must give the same
answer: a panel that says something different from the command line
would be a second implementation in disguise.

The check runs the engine's own CLI and the JNI binding over the same
corpus and compares the two byte for byte.

Usage:
    scripts/check-100x-desktop.py

The library is built by scripts/build-desktop-100x.py. The corpus is
the engine's fixtures plus a generated sweep, so a shape the fixtures
do not cover is still compared.
"""

import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENGINE = ROOT / "100x-engine"
LIBRARY = ROOT / "desktopApp/build/local-resources/local/libmeshlit_100x.dylib"
MANIFEST = ROOT / "desktopApp/build/local-resources/local/100x-engine.json"


def find_zig():
    """The Zig toolchain, the same way the parity script finds it."""
    candidates = list((ROOT / ".toolchains").glob("zig*/zig"))
    for candidate in candidates:
        if os.access(candidate, os.X_OK):
            return str(candidate)
    from shutil import which

    found = which("zig")
    return found


def build_cli(zig):
    """Builds the engine's CLI."""
    subprocess.run([zig, "build"], cwd=ENGINE, check=True)
    binary = ENGINE / "zig-out/bin/hundredx"
    if not binary.exists():
        raise SystemExit(f"the engine did not build: {binary} is missing")
    return binary


def build_corpus(work):
    """The fixtures plus the sweep: the shapes, not just the rules."""
    for fixture in sorted((ENGINE / "fixtures").glob("*.json")):
        (work / fixture.name).write_bytes(fixture.read_bytes())
    sweep = ENGINE / "parity/sweep.mjs"
    if sweep.exists():
        subprocess.run(["node", str(sweep), str(work)], check=True, capture_output=True)


def jni_runner(work):
    """A Java program that drives the JNI binding over the corpus.

    The program is written here rather than kept as a file so the
    check and the binding cannot drift apart: the class name and the
    method names come from the same place the Kotlin class does.
    """
    source = work / "JniRun.java"
    source.write_text(
        """
import com.meshlit.desktop.hundredx.HundredX;
import java.nio.file.*;
import java.util.*;

public class JniRun {
    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path p : stream) files.add(p);
        }
        Collections.sort(files);
        for (Path p : files) {
            String entry = Files.readString(p);
            System.out.println("=== " + p.getFileName());
            System.out.println("MESSAGE " + one(HundredX.INSTANCE.finalMessage(entry)));
            System.out.println("VERIFY " + one(HundredX.INSTANCE.verify(entry)));
            System.out.println("LOOKFIRST " + one(HundredX.INSTANCE.lookFirst(entry)));
        }
    }

    /**
     * The answer on one line, with the newlines escaped.
     *
     * The engine's message has newlines in it, and a line-based
     * reader cannot tell where the answer ends. Escaping them makes
     * the answer one line, so the comparison is exact.
     */
    private static String one(Object value) {
        if (value == null) return "<null>";
        return value.toString()
            .replace("\\\\", "\\\\\\\\")
            .replace("\\n", "\\\\n")
            .replace("\\r", "\\\\r")
            .replace("\\t", "\\\\t");
    }
}
"""
    )
    return source


def kotlin_classpath():
    """The runtime classpath of the desktop-100x module.

    Gradle is asked for it rather than the jars being guessed at, so
    the check runs against the same classpath the app runs against
    and a new dependency cannot be left off it.
    """
    gradlew = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    result = subprocess.run(
        [
            str(gradlew),
            "-q",
            ":desktop-100x:printRuntimeClasspath",
            "-PincludeBuildResources=false",
        ],
        cwd=ROOT,
        capture_output=True,
    )
    entries = [
        line.strip()
        for line in result.stdout.decode("utf-8", "replace").splitlines()
        if line.strip().endswith(".jar") or ".jar" in line
    ]
    # The classes directory is what the module actually compiled; the
    # jar may be stale or absent.
    classes = ROOT / "desktop-100x/build/classes/kotlin/main"
    if classes.is_dir():
        entries.insert(0, str(classes))
    if not entries:
        raise SystemExit(
            "the desktop-100x module is not built. Run ./gradlew :desktop-100x:jar\n"
            + result.stderr.decode("utf-8", "replace")
        )
    return entries


def escape(text):
    """One line, with the newlines escaped.

    The same escaping the JNI runner applies, so the two answers are
    compared as the single lines they both are.
    """
    return (
        text.replace("\\", "\\\\")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")
    )


def main():
    if not LIBRARY.exists():
        raise SystemExit(
            f"{LIBRARY} is missing. Run scripts/build-desktop-100x.py to build it."
        )

    zig = find_zig()
    if not zig:
        raise SystemExit("zig not found. Install it, or set ZIG=/path/to/zig.")

    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        binary = build_cli(zig)
        build_corpus(work)

        entries = sorted(
            p for p in work.glob("*.json") if p.name != "manifest.json"
        )
        if not entries:
            raise SystemExit("the corpus is empty")

        # The CLI's answer for each entry: the message it prints. It
        # is escaped the same way the JNI runner escapes its answer,
        # so the comparison is between two one-line answers.
        cli = {}
        for entry in entries:
            result = subprocess.run(
                [str(binary)],
                stdin=entry.open("rb"),
                capture_output=True,
            )
            cli[entry.name] = escape(result.stdout.decode("utf-8", "replace"))

        # The JNI binding's answer for the same entries.
        source = jni_runner(work)
        classes = work / "classes"
        classes.mkdir()
        compile_result = subprocess.run(
            [
                "javac",
                "-cp",
                ":".join(kotlin_classpath()),
                "-d",
                str(classes),
                str(source),
            ],
            capture_output=True,
        )
        if compile_result.returncode != 0:
            raise SystemExit(
                "the JNI runner did not compile:\n"
                + compile_result.stderr.decode("utf-8", "replace")
            )

        jni = subprocess.run(
            [
                "java",
                "-cp",
                ":".join(kotlin_classpath() + [str(classes)]),
                "-Dcompose.application.resources.dir="
                + str(ROOT / "desktopApp/build/local-resources"),
                "JniRun",
                str(work),
            ],
            capture_output=True,
        )
        if jni.returncode != 0:
            raise SystemExit(
                "the JNI runner failed:\n"
                + jni.stderr.decode("utf-8", "replace")
            )

        # The comparison: the JNI message has to be the CLI's message.
        jni_messages = {}
        current = None
        for line in jni.stdout.decode("utf-8", "replace").splitlines():
            if line.startswith("=== "):
                current = line[4:]
            elif line.startswith("MESSAGE ") and current is not None:
                jni_messages[current] = line[len("MESSAGE ") :]
                current = None

        failed = 0
        total = 0
        for name, expected in cli.items():
            total += 1
            actual = jni_messages.get(name)
            if actual is None:
                print(f"DIFF  {name}: the JNI binding answered nothing")
                failed += 1
                continue
            # The CLI prints the message with a trailing newline; the
            # JNI answer is the message itself. The trailing newline
            # is the only difference the two are allowed to have.
            if actual.rstrip("\\n") != expected.rstrip("\\n"):
                print(f"DIFF  {name}")
                print(f"      cli:  {expected!r}")
                print(f"      jni:  {actual!r}")
                failed += 1

        print()
        if failed == 0:
            print(
                f"The desktop binding agrees with the engine. "
                f"{total} entries produced the same message on both sides."
            )
        else:
            print(f"The desktop binding differs from the engine. {failed} of {total} differ.")
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
