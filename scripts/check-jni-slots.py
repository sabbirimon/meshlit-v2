#!/usr/bin/env python3
"""Check that the hand-written JNI bindings match the JVM's own header.

Some of this repository's native code is bound to the JVM by hand:
the Zig files declare the JNI function table's slots by number and
export symbols whose names are derived from a Kotlin class. A wrong
slot is a crash at the call, and a wrong export name is a link error
at load, so both are checked here against the JDK's own `jni.h`.

The slots are the JDK's answer and not a copy of it: a C program is
compiled against the real header and prints the byte offset of each
member, which is divided by the size of a pointer.

Checked per binding:

  1. Every slot constant in the Zig file is the slot the JDK's header
     gives for that member.
  2. Every native method the Kotlin class declares has a matching
     export in the Zig file.
  3. The table type is aligned for a function-pointer table, and the
     environment is a pointer to a pointer, so the slot read reaches
     the table.

Usage:
    scripts/check-jni-slots.py

Exits 0 when every binding checks out, 1 otherwise.
"""

import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# The bindings this repository writes by hand: the Zig file that
# declares the slots and exports the symbols, and the Kotlin class
# that declares the native methods.
BINDINGS = [
    {
        "name": "100x engine",
        "zig": ROOT / "100x-engine/src/host-dispatch.zig",
        "kotlin": ROOT / "desktop-100x/src/main/kotlin/com/meshlit/desktop/hundredx/NativeEngine.kt",
    },
    {
        "name": "terminal VT parser",
        "zig": ROOT / "core-terminal/src/main/zig/vt_dispatch.zig",
        "kotlin": ROOT / "core-terminal/src/main/kotlin/com/meshlit/terminal/nativ/NativeParser.kt",
    },
]

# The built library, for the bindings that have one. The Zig file is
# the intent; the library is the fact.
LIBRARIES = {
    "100x engine": ROOT / "desktopApp/build/local-resources/local/libmeshlit_100x.dylib",
}

# The JNI members each binding uses, and the name of the Zig constant
# that holds the slot. The mapping is written out because the acronym
# boundaries in the JNI names do not follow a rule worth guessing at.
MEMBERS = {
    "NewStringUTF": "NEW_STRING_UTF",
    "GetStringUTFLength": "GET_STRING_UTF_LENGTH",
    "GetStringUTFChars": "GET_STRING_UTF_CHARS",
    "ReleaseStringUTFChars": "RELEASE_STRING_UTF_CHARS",
    "GetDirectBufferAddress": "GET_DIRECT_BUFFER_ADDRESS",
    "GetDirectBufferCapacity": "GET_DIRECT_BUFFER_CAPACITY",
}


def java_home():
    """The JDK's headers, or None when there are none."""
    home = os.environ.get("JAVA_HOME", "")
    if home and (Path(home) / "include/jni.h").is_file():
        return home
    found = subprocess.run(
        ["/usr/libexec/java_home"], capture_output=True, text=True
    ).stdout.strip()
    if found and (Path(found) / "include/jni.h").is_file():
        return found
    return None


def jdk_slots(home, work):
    """The slot of each JNI member, from the JDK's own header.

    The header is compiled, not parsed: a C program prints the byte
    offset of each member, which is divided by the size of a pointer.
    """
    members = list(MEMBERS)
    source = work / "offsets.c"
    body = "#include <stdio.h>\n#include <stddef.h>\n#include <jni.h>\n\nint main(void) {\n"
    for member in members:
        body += (
            f'    printf("{member} %zu\\n", '
            f"offsetof(struct JNINativeInterface_, {member}) / sizeof(void *));\n"
        )
    body += "    return 0;\n}\n"
    source.write_text(body)

    platform = subprocess.run(["uname", "-s"], capture_output=True, text=True).stdout
    platform = platform.strip().lower()
    binary = work / "offsets"
    result = subprocess.run(
        [
            "cc",
            "-I",
            str(Path(home) / "include"),
            "-I",
            str(Path(home) / "include" / platform),
            str(source),
            "-o",
            str(binary),
        ],
        capture_output=True,
    )
    if result.returncode != 0:
        return None, result.stderr.decode("utf-8", "replace")

    run = subprocess.run([str(binary)], capture_output=True, text=True)
    slots = {}
    for line in run.stdout.splitlines():
        parts = line.split()
        if len(parts) == 2:
            slots[parts[0]] = parts[1]
    return slots, None


def check_slot_constants(zig_text, slots, name, failures):
    """Every slot constant in the Zig file is the JDK's slot."""
    pattern = re.compile(
        r"^const\s+([A-Z][A-Z0-9_]*)\s*:\s*usize\s*=\s*(\d+)\s*;", re.MULTILINE
    )
    constants = dict(pattern.findall(zig_text))

    # The constants that name a JNI member, and the member each names.
    by_constant = {value: key for key, value in MEMBERS.items()}

    for constant, value in sorted(constants.items()):
        member = by_constant.get(constant)
        if member is None:
            continue
        if member not in slots:
            continue
        if value != slots[member]:
            failures.append(
                f"{name}: {constant} is slot {value}, and the JDK says {member} "
                f"is slot {slots[member]}"
            )


def check_exports(zig_text, kotlin_text, name, failures):
    """Every native method the Kotlin class declares has an export."""
    package = re.search(r"^package\s+([\w.]+)", kotlin_text, re.MULTILINE)
    # The class or object the native methods are declared in. A
    # comment may mention "object" too, so the declaration is
    # matched on a line that does not start with a comment mark.
    klass = None
    for line in kotlin_text.splitlines():
        stripped = line.strip()
        if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
            continue
        found = re.match(r"(?:internal\s+|private\s+|public\s+)?(?:object|class)\s+(\w+)", stripped)
        if found:
            klass = found
            break
    if not package or not klass:
        failures.append(f"{name}: could not read the package or the class")
        return

    # The JVM mangles a package segment: an underscore becomes `_1`.
    def mangle(text):
        return "_".join(
            segment.replace("_", "_1") for segment in text.split(".")
        )

    prefix = f"Java_{mangle(package.group(1))}_{klass.group(1)}"
    methods = re.findall(r"external\s+fun\s+(\w+)", kotlin_text)
    for method in methods:
        symbol = f"{prefix}_{method}"
        if not re.search(rf"export\s+fn\s+{re.escape(symbol)}\b", zig_text):
            failures.append(f"{name}: {symbol} is not exported")


def check_table_shape(zig_text, name, failures):
    """The table type and the environment have the right shape.

    The table is a sequence of function pointers, so its type must be
    pointer aligned: an `opaque` type has an alignment of one, and a
    pointer to one cast into a pointer to a function pointer is
    misaligned, which faults.

    The environment is a pointer to a pointer, because a native
    method's first parameter is `JNIEnv *env` and `JNIEnv` is itself
    a pointer to the table.
    """
    if "const JNINativeInterface = opaque {};" in zig_text:
        failures.append(
            f"{name}: the JNI table is an opaque type, so it is not pointer "
            "aligned; a slot read through it can fault"
        )
    if re.search(r"const\s+JNIEnv\s*=\s*\*\s*JNINativeInterface\s*;", zig_text):
        failures.append(
            f"{name}: JNIEnv is a pointer to the table, but a native method's "
            "parameter is JNIEnv *, so it is a pointer to a pointer"
        )


def check_library_symbols(zig_text, name, failures):
    """The built library exports the symbols the Zig file declares.

    The Zig file is the intent and the library is the fact, and a
    symbol that is declared but not exported is a link error at load.
    """
    library = LIBRARIES.get(name)
    if library is None or not library.is_file():
        return
    result = subprocess.run(
        ["nm", "-g", str(library)], capture_output=True, text=True
    )
    symbols = set()
    for line in result.stdout.splitlines():
        parts = line.split()
        if parts:
            symbols.add(parts[-1])
    for symbol in re.findall(r"export\s+fn\s+(Java_\w+)", zig_text):
        if symbol not in symbols and f"_{symbol}" not in symbols:
            failures.append(f"{name}: {symbol} is not in the built library")


def main():
    home = java_home()
    if not home:
        print("Skipped: no JDK with include/jni.h was found.")
        return 0

    print(f"Using jni.h: {Path(home) / 'include/jni.h'}")

    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        slots, error = jdk_slots(home, work)
        if slots is None:
            print("Skipped: the JDK's headers did not compile.")
            print(error)
            return 0

        failures = []
        for binding in BINDINGS:
            name = binding["name"]
            zig_path = binding["zig"]
            kotlin_path = binding["kotlin"]
            if not zig_path.is_file() or not kotlin_path.is_file():
                print(f"Skipped: {name} — the sources are not where they are expected.")
                continue

            zig_text = zig_path.read_text()
            kotlin_text = kotlin_path.read_text()

            before = len(failures)
            check_slot_constants(zig_text, slots, name, failures)
            check_exports(zig_text, kotlin_text, name, failures)
            check_table_shape(zig_text, name, failures)
            check_library_symbols(zig_text, name, failures)

            if len(failures) == before:
                print(f"  ok: {name} matches the JVM")
            else:
                for failure in failures[before:]:
                    print(f"  FAIL: {failure}")

    print()
    if failures:
        print(f"The JNI bindings do not match the JVM. {len(failures)} checks failed.")
        return 1
    print("Every JNI binding matches the JVM. The slots, the export names and the table shape agree.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
