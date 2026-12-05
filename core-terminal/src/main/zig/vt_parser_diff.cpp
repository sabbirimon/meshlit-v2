// vt_parser_diff.cpp — Differential harness: C++ parser vs Zig parser.
//
// The Zig port must produce byte-identical action buffers to the C++
// original for every input. This harness compiles both, feeds them
// the same bytes, and compares the resulting int32 buffers.
//
// It is a developer tool, not part of the Android build. Run it with
//     scripts/check-vt-parser-parity.sh
//
// The Zig side is built as a plain static library with a C ABI
// wrapper, so the two can be linked into one host binary.

#include "vt_parser.h"

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

extern "C" {

// The Zig build exposes the same entry point under a distinct name.
void vt_zig_parse(const uint8_t* bytes, int32_t length, int32_t* out, int32_t out_cap, int32_t* written);
}

namespace {

// Runs the C++ parser into a fresh heap buffer.
std::vector<int32_t> runCpp(const uint8_t* bytes, int32_t length) {
    vt::ActionBuffer buf;
    vt::parse(bytes, length, buf);
    return std::vector<int32_t>(buf.data, buf.data + buf.length);
}

// Runs the Zig parser into a fresh heap buffer.
std::vector<int32_t> runZig(const uint8_t* bytes, int32_t length) {
    const int32_t cap = length * 8 + 64;
    std::vector<int32_t> out(static_cast<size_t>(cap), 0);
    int32_t written = 0;
    vt_zig_parse(bytes, length, out.data(), cap, &written);
    out.resize(static_cast<size_t>(written));
    return out;
}

int failures = 0;

void compare(const char* name, const std::vector<uint8_t>& input) {
    const auto cpp = runCpp(input.data(), static_cast<int32_t>(input.size()));
    const auto zig = runZig(input.data(), static_cast<int32_t>(input.size()));
    if (cpp.size() != zig.size()) {
        std::printf("FAIL %-28s length cpp=%zu zig=%zu\n", name, cpp.size(), zig.size());
        ++failures;
        return;
    }
    for (size_t i = 0; i < cpp.size(); ++i) {
        if (cpp[i] != zig[i]) {
            std::printf("FAIL %-28s word %zu cpp=%d zig=%d\n", name, i, cpp[i], zig[i]);
            ++failures;
            return;
        }
    }
    std::printf("ok   %-28s (%zu words)\n", name, cpp.size());
}

std::vector<uint8_t> bytes(const char* s) {
    return std::vector<uint8_t>(s, s + std::strlen(s));
}

}  // namespace

int main() {
    compare("printable", bytes("hello world"));
    compare("csi params", bytes("\x1b[1;31m"));
    compare("csi no params", bytes("\x1b[m"));
    compare("csi private", bytes("\x1b[?25h"));
    compare("csi intermediate", bytes("\x1b[12 q"));
    compare("csi subparams", bytes("\x1b[1:2:3m"));
    compare("esc final", bytes("\x1b="));
    compare("esc esc", bytes("\x1b\x1b[1m"));
    compare("osc bel", bytes("\x1b]0;title\x07"));
    compare("osc st", bytes("\x1b]0;title\x1b\\"));
    compare("osc eof", bytes("\x1b]0;title"));
    compare("osc no cmd", bytes("\x1b]text\x07"));
    compare("dcs bel", bytes("\x1bPabc\x07"));
    compare("charset", bytes("\x1b(B"));
    compare("c0 only", bytes("\n\r\t\x07"));
    compare("mixed", bytes("A\x1b[1mB\x1b]0;t\x07C\x1b=D"));
    compare("empty", bytes(""));

    // A pseudo-random soak over the byte range, to shake out states
    // the hand-written cases miss.
    uint32_t state = 0x12345678u;
    for (int round = 0; round < 200; ++round) {
        std::vector<uint8_t> input;
        const int len = 1 + static_cast<int>(state % 200u);
        for (int i = 0; i < len; ++i) {
            state = state * 1664525u + 1013904223u;
            input.push_back(static_cast<uint8_t>(state >> 24));
        }
        compare("soak", input);
        if (failures > 20) break;
    }

    if (failures > 0) {
        std::printf("\n%d mismatch(es)\n", failures);
        return 1;
    }
    std::printf("\nAll parity checks passed.\n");
    return 0;
}
