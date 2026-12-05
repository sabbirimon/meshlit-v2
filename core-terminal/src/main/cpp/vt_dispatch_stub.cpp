// vt_dispatch_stub.cpp — An empty translation unit for the Zig build.
//
// When the VT parser is built from Zig, the JNI entry points live in
// `vt_dispatch.zig` and are linked into `libvt_native.so` from the
// object Zig produces. CMake still needs at least one C++ source for
// the shared library target, so this file provides one.
//
// It is deliberately empty: the Zig implementation is the whole
// parser, and this file adds nothing to the binary.

namespace {

// A translation unit with no external symbols can be optimized away
// entirely by the linker, which would leave the target with no
// objects to link. An unused, hidden function with internal linkage
// keeps the object alive without adding a symbol to the dynamic
// table.
[[maybe_unused]] void vtKeepTheObjectAlive() {}

}  // namespace
