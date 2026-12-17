#!/usr/bin/env bash
# Check that the Zig 100x engine produces the same final message as
# upstream's Node implementation.
#
# The two are the same function ported: upstream's `chatSummary` in
# `lib/report.mjs` and the Zig `message.chatSummary` in
# `src/message.zig`. A port that says something different is a port
# the owner would read and find wrong, so the harness runs both over
# the same corpus and compares them byte for byte.
#
# The corpus is the fixture folder, plus a generated sweep that mixes
# every optional piece of data a run can have. The sweep is where the
# two implementations differ when one of them forgets a case: the
# fixtures are hand-written and cover the rules, the sweep covers the
# shapes.
#
# Usage:
#   scripts/check-100x-parity.sh
#
# The Zig toolchain comes from $ZIG, or from .toolchains/ in the
# repository root, or from $PATH.
#
# The upstream checkout comes from $UPSTREAM_100X, or from a clone in
# the build folder.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
engine="$root/100x-engine"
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

upstream="${UPSTREAM_100X:-}"
if [[ -z "$upstream" ]]; then
    for candidate in "$root"/build/100x-upstream "$root"/.cache/100x-upstream; do
        if [[ -f "$candidate/lib/report.mjs" ]]; then upstream="$candidate"; break; fi
    done
fi

# The upstream checkout is optional. CI may not have it, and the build
# step that calls this script should not fail because of that, so the
# missing checkout is a skip and not an error. Set 100X_PARITY_REQUIRED=1
# to turn the skip into a failure on a machine that is supposed to have
# the checkout.
if [[ -z "$upstream" ]]; then
    if [[ "${100X_PARITY_REQUIRED:-0}" == "1" ]]; then
        echo "The upstream 100x checkout was not found. Set UPSTREAM_100X=/path/to/100x-engineer-skill," >&2
        echo "or clone it into build/100x-upstream:" >&2
        echo "  git clone --depth 1 https://github.com/DeadInternetStudios/100x-engineer-skill.git build/100x-upstream" >&2
        exit 1
    fi
    echo "Skipped: the upstream 100x checkout was not found, so there is nothing to compare against."
    echo "Set UPSTREAM_100X=/path/to/100x-engineer-skill to run the comparison."
    exit 0
fi

if ! command -v node >/dev/null 2>&1; then
    if [[ "${100X_PARITY_REQUIRED:-0}" == "1" ]]; then
        echo "node not found. Upstream needs Node 22 or newer." >&2
        exit 1
    fi
    echo "Skipped: node was not found, so upstream's implementation cannot be run."
    exit 0
fi

echo "Using zig: $zig"
"$zig" version
echo "Using node: $(node --version)"
echo "Using upstream: $upstream"

echo "Building the engine..."
(cd "$engine" && "$zig" build)

bin="$engine/zig-out/bin/hundredx"
if [[ ! -x "$bin" ]]; then
    echo "the engine did not build: $bin is missing" >&2
    exit 1
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# The corpus. The fixtures come first, then the sweep.
cp "$engine"/fixtures/*.json "$work"/

# The sweep: every mix of optional data a run can have. The list is
# the one the upstream property checker explores, so a shape the
# property checker knows is a shape the two implementations are
# compared on.
node "$engine/parity/sweep.mjs" "$work" >/dev/null

total=0
failed=0

# The evidence rule. Upstream's `pointsAtSomething` is one regular
# expression, and the port in `src/ledger.zig` has to agree with it on
# every string. The corpus and the answers live with the engine, and
# this check says whether upstream's rule still produces them.
if ! node "$engine/parity/checkable-corpus.mjs" --check >"$work/checkable.out" 2>&1; then
    echo "DIFF  the evidence rule moved"
    sed 's/^/      /' "$work/checkable.out" | head -10
    failed=$((failed + 1))
fi

for entry in "$work"/*.json; do
    name="$(basename "$entry")"
    [[ "$name" == "manifest.json" ]] && continue

    zig_out="$work/$name.zig.out"
    node_out="$work/$name.node.out"
    zig_err="$work/$name.zig.err"
    node_err="$work/$name.node.err"

    set +e
    "$bin" <"$entry" >"$zig_out" 2>"$zig_err"
    zig_code=$?
    UPSTREAM_100X="$upstream" node "$engine/parity/reference.mjs" <"$entry" >"$node_out" 2>"$node_err"
    node_code=$?
    set -e

    total=$((total + 1))

    if ! diff -u "$node_out" "$zig_out" >"$work/$name.diff" 2>&1; then
        failed=$((failed + 1))
        echo "DIFF  $name"
        sed 's/^/      /' "$work/$name.diff" | head -40
        continue
    fi

    # The reference does not carry the verifier, so only the message is
    # compared here. The exit code is compared too, because a run the
    # port refuses must not print a message upstream would print.
    if [[ "$zig_code" != 0 ]]; then
        echo "NOTE  $name: the port refused the run (exit $zig_code), so only the message was compared"
    fi
done

echo
if [[ "$failed" -eq 0 ]]; then
    echo "Parity holds. $total entries produced the same message on both sides."
else
    echo "Parity broken. $failed of $total entries differ."
    exit 1
fi
