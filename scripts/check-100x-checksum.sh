#!/usr/bin/env bash
# Check that the host refuses a library that does not match its
# checksum.
#
# The host loads a native library and runs code in it, so the bytes
# that get loaded have to be the bytes the build made. A library that
# was swapped, half-written or built from something else has to be a
# refusal, not a load.
#
# The check copies the real library and its manifest into a scratch
# directory, breaks the copy in three ways, and asks the host to load
# each one. A refusal is the pass; a load is the failure.
#
# Usage:
#   scripts/check-100x-checksum.sh
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
resources="$root/desktopApp/build/local-resources"
library="$resources/local/libmeshlit_100x.dylib"
manifest="$resources/local/100x-engine.json"

if [[ ! -f "$library" || ! -f "$manifest" ]]; then
    echo "Skipped: the engine is not built. Run scripts/build-desktop-100x.py."
    exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# The Kotlin class that does the loading, and the classpath it needs.
# The classpath is colon-separated: that is what the JVM reads.
classpath="$(
    cd "$root" && ./gradlew -q :desktop-100x:printRuntimeClasspath 2>/dev/null \
        | grep -E '\.jar$' | paste -sd: -
)"
classes="$root/desktop-100x/build/classes/kotlin/main"
if [[ -z "$classpath" || ! -d "$classes" ]]; then
    echo "Skipped: the desktop-100x module is not built. Run ./gradlew :desktop-100x:jar"
    exit 0
fi

cat >"$work/LoadCheck.java" <<'EOF'
import com.meshlit.desktop.hundredx.HundredX;

public class LoadCheck {
    public static void main(String[] args) {
        boolean available = HundredX.INSTANCE.getAvailable();
        String reason = HundredX.INSTANCE.getUnavailableReason();
        System.out.println("AVAILABLE " + available);
        System.out.println("REASON " + (reason == null ? "<none>" : reason));
    }
}
EOF

javac -cp "$classes:$classpath" -d "$work" "$work/LoadCheck.java" 2>/dev/null || {
    echo "Skipped: the check program did not compile."
    exit 0
}

failed=0

# Asks the host about the library in a given resources directory.
ask() {
    java -cp "$classes:$classpath:$work" \
        -Dcompose.application.resources.dir="$1" \
        LoadCheck 2>&1 || true
}

echo "The real library:"
answer="$(ask "$resources")"
echo "$answer" | sed 's/^/  /'
if echo "$answer" | grep -q "AVAILABLE true"; then
    echo "  ok: the real library loads"
else
    echo "  FAIL: the real library did not load"
    failed=$((failed + 1))
fi

# 1. A library with one byte changed.
broken="$work/broken"
mkdir -p "$broken/local"
cp "$manifest" "$broken/local/100x-engine.json"
cp "$library" "$broken/local/libmeshlit_100x.dylib"
printf '\x00' | dd of="$broken/local/libmeshlit_100x.dylib" bs=1 seek=1000 conv=notrunc 2>/dev/null

echo
echo "A library with one byte changed:"
answer="$(ask "$broken")"
echo "$answer" | sed 's/^/  /'
if echo "$answer" | grep -q "AVAILABLE false"; then
    echo "  ok: refused"
else
    echo "  FAIL: the changed library was loaded"
    failed=$((failed + 1))
fi

# 2. A manifest whose checksum is for a different library.
swapped="$work/swapped"
mkdir -p "$swapped/local"
cp "$library" "$swapped/local/libmeshlit_100x.dylib"
python3 - "$manifest" "$swapped/local/100x-engine.json" <<'EOF'
import json, sys
manifest = json.load(open(sys.argv[1]))
manifest["sha256"] = "0" * 64
json.dump(manifest, open(sys.argv[2], "w"))
EOF

echo
echo "A manifest with the wrong checksum:"
answer="$(ask "$swapped")"
echo "$answer" | sed 's/^/  /'
if echo "$answer" | grep -q "AVAILABLE false"; then
    echo "  ok: refused"
else
    echo "  FAIL: the library was loaded against a wrong checksum"
    failed=$((failed + 1))
fi

# 3. A manifest that names a library outside the local folder.
escape="$work/escape"
mkdir -p "$escape/local"
cp "$library" "$escape/local/libmeshlit_100x.dylib"
python3 - "$manifest" "$escape/local/100x-engine.json" <<'EOF'
import json, sys
manifest = json.load(open(sys.argv[1]))
manifest["library"] = "../../../usr/lib/libsomethingelse.dylib"
json.dump(manifest, open(sys.argv[2], "w"))
EOF

echo
echo "A manifest naming a library outside the local folder:"
answer="$(ask "$escape")"
echo "$answer" | sed 's/^/  /'
if echo "$answer" | grep -q "AVAILABLE false"; then
    echo "  ok: refused"
else
    echo "  FAIL: the library path was not checked"
    failed=$((failed + 1))
fi

# 4. No manifest at all.
empty="$work/empty"
mkdir -p "$empty/local"
cp "$library" "$empty/local/libmeshlit_100x.dylib"

echo
echo "A missing manifest:"
answer="$(ask "$empty")"
echo "$answer" | sed 's/^/  /'
if echo "$answer" | grep -q "AVAILABLE false"; then
    echo "  ok: refused"
else
    echo "  FAIL: the engine loaded without a manifest"
    failed=$((failed + 1))
fi

echo
if [[ "$failed" -eq 0 ]]; then
    echo "The checksum guard holds. A library that does not match is refused."
else
    echo "The checksum guard does not hold. $failed checks failed."
    exit 1
fi
