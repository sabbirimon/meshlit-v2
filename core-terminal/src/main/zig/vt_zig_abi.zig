//! vt_zig_abi.zig — A plain C ABI wrapper around the Zig parser.
//!
//! This exists only for the differential parity harness
//! (`vt_parser_diff.cpp`), which links the C++ and the Zig parser
//! into one host binary and compares their output. The Android build
//! uses `vt_dispatch.zig` instead, which speaks JNI directly.
//!
//! The wrapper grows its own buffer rather than borrowing one, so
//! the harness sees the complete action stream no matter how large
//! it is.

const std = @import("std");
const parser = @import("vt_parser.zig");

export fn vt_zig_parse(
    bytes: [*]const u8,
    length: i32,
    out: [*]i32,
    out_cap: i32,
    written: *i32,
) void {
    const allocator = std.heap.page_allocator;
    var buffer = parser.ActionBuffer.init(allocator);
    defer buffer.deinit();

    const input: []const u8 = bytes[0..@intCast(length)];
    parser.parse(input, &buffer);

    const count = @min(buffer.length, @as(usize, @intCast(out_cap)));
    if (count > 0) {
        const source = buffer.data.?;
        @memcpy(out[0..count], source[0..count]);
    }
    written.* = @intCast(count);
}
