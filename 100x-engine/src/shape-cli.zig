//! The shape checker, on the command line.
//!
//! It runs the property check over every mix of optional data a run
//! can have, and prints what it found. Nothing is read from disk: the
//! model is the model, so the check needs nothing but the engine.
//!
//! Usage:
//!   hundredx-shape [--json] [--dump-states]

const std = @import("std");
const shape_check = @import("shape-check.zig");

pub fn main(init: std.process.Init) !void {
    const io = init.io;
    const allocator = init.arena.allocator();

    const args = try std.process.Args.toSlice(init.minimal.args, allocator);
    var as_json = false;
    var dump_states = false;
    for (args) |arg| {
        if (std.mem.eql(u8, arg, "--json")) as_json = true;
        if (std.mem.eql(u8, arg, "--dump-states")) dump_states = true;
    }

    const report = try shape_check.runCheck(allocator);

    var out = std.ArrayList(u8).empty;

    if (dump_states) {
        // The state set, one line per state, so it can be compared
        // with another implementation's.
        try out.appendSlice(allocator, report.reached);
        try std.Io.File.stdout().writeStreamingAll(io, out.items);
        return;
    }

    if (as_json) {
        try out.print(allocator, "{{\n  \"states\": {d},\n  \"transitions\": {d},\n  \"deepest\": {d},\n  \"exhaustive\": {s},\n  \"checks\": [", .{
            report.states,
            report.transitions,
            report.deepest,
            if (report.exhaustive) "true" else "false",
        });
        for (shape_check.INVARIANTS, 0..) |name, index| {
            if (index > 0) try out.append(allocator, ',');
            try out.print(allocator, "\n    {{\"name\": \"{s}\", \"ok\": {s}}}", .{
                name,
                if (report.held[index]) "true" else "false",
            });
        }
        try out.appendSlice(allocator, "\n  ],\n  \"findings\": [");
        for (report.findings, 0..) |finding, index| {
            if (index > 0) try out.append(allocator, ',');
            try out.print(allocator, "\n    {{\"name\": \"{s}\", \"detail\": \"{s}\", \"count\": {d}}}", .{
                finding.name,
                finding.detail,
                finding.count,
            });
        }
        try out.appendSlice(allocator, "\n  ]\n}\n");
    } else {
        try out.print(allocator, "Model: the final message, every mix of optional data. {d} states, {d} transitions, deepest path {d}.\n", .{
            report.states,
            report.transitions,
            report.deepest,
        });
        try out.appendSlice(allocator, if (report.exhaustive)
            "Exhaustive. Every reachable state was visited, so a pass is a proof for this model and these bounds.\n"
        else
            "BOUNDED. A pass means nothing was found in what was visited, not a proof.\n");

        // Each invariant on its own line, the way upstream's checker
        // reports them, so a fault names itself.
        for (shape_check.INVARIANTS, 0..) |name, index| {
            try out.print(allocator, "{s}  {s}. {d} states checked.\n", .{
                if (report.held[index]) "pass" else "FAIL",
                name,
                report.states,
            });
        }

        if (report.findings.len > 0) {
            try out.print(allocator, "\n{d} findings:\n", .{report.findings.len});
            for (report.findings) |finding| {
                try out.print(allocator, "  {s} (x{d}): {s}\n", .{ finding.name, finding.count, finding.detail });
            }
        }
    }

    try std.Io.File.stdout().writeStreamingAll(io, out.items);
    if (report.findings.len > 0) std.process.exit(1);
}
