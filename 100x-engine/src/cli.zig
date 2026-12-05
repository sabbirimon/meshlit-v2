//! The engine driver.
//!
//! It reads one run entry as JSON on stdin and writes two things:
//! the final message on stdout, and the verifier's verdict on stderr.
//! That is exactly what the differential parity harness needs, because
//! upstream's `chatSummary` and `validateRun` produce the same two
//! things from the same entry.
//!
//! The JSON is upstream's run entry shape, so the harness can feed
//! both implementations the same file without a translation layer.
//! The entry itself is parsed by `entry.zig`, which the desktop
//! host's native binding uses too: one parser, so the two callers
//! cannot drift apart.

const std = @import("std");
const entry_mod = @import("entry.zig");
const message = @import("message.zig");
const verify = @import("verify.zig");

/// Reads the whole of stdin.
fn readAll(io: std.Io, allocator: std.mem.Allocator) ![]u8 {
    const file = std.Io.File.stdin();
    var buffer: [4096]u8 = undefined;
    var reader = file.reader(io, &buffer);
    return reader.interface.allocRemaining(allocator, .limited(64 * 1024 * 1024));
}

/// Writes the whole of a slice to a file.
///
/// The write is streaming, so it lands at the end of the file. A
/// positional writer would start at offset zero every time it was
/// made, and the second write would land on top of the first.
fn writeAll(io: std.Io, file: std.Io.File, bytes: []const u8) !void {
    try file.writeStreamingAll(io, bytes);
}

pub fn main() !void {
    var threaded = std.Io.Threaded.init(std.heap.page_allocator, .{});
    defer threaded.deinit();
    const io = threaded.io();

    var arena = std.heap.ArenaAllocator.init(std.heap.page_allocator);
    defer arena.deinit();
    const allocator = arena.allocator();

    const raw = try readAll(io, allocator);
    if (raw.len == 0) {
        try writeAll(io, std.Io.File.stderr(), "the engine needs a run entry on stdin\n");
        std.process.exit(2);
    }

    const parsed = std.json.parseFromSlice(entry_mod.Entry, allocator, raw, .{
        .ignore_unknown_fields = true,
        .allocate = .alloc_always,
    }) catch |err| {
        const line = try std.fmt.allocPrint(
            allocator,
            "the run entry is not JSON: {s}\n",
            .{@errorName(err)},
        );
        try writeAll(io, std.Io.File.stderr(), line);
        std.process.exit(2);
    };
    defer parsed.deinit();

    const entry = parsed.value;
    var lists = entry_mod.ContextLists{};
    const run = entry_mod.toRun(allocator, entry, &lists);
    const state = entry_mod.toRunState(entry);

    // The message.
    const summary = try message.chatSummary(allocator, run);
    try writeAll(io, std.Io.File.stdout(), summary);
    if (summary.len > 0 and summary[summary.len - 1] != '\n') {
        try writeAll(io, std.Io.File.stdout(), "\n");
    }

    // The verdict, on stderr, so stdout stays exactly the message.
    const context = try entry_mod.toVerifyContext(allocator, entry, &lists);
    const verdict = try verify.validateRun(allocator, state, context);
    for (verdict.errors) |problem| {
        const line = try std.fmt.allocPrint(allocator, "ERROR: {s}\n", .{problem});
        try writeAll(io, std.Io.File.stderr(), line);
    }
    for (verdict.warnings) |warning| {
        const line = try std.fmt.allocPrint(allocator, "WARN: {s}\n", .{warning});
        try writeAll(io, std.Io.File.stderr(), line);
    }
    if (verdict.errors.len > 0) std.process.exit(1);
}
