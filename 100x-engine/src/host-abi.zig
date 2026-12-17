//! The host ABI: a plain C boundary over the engine.
//!
//! The desktop host calls the engine over this boundary, and so does
//! any other host that wants the rules without the tools. The shape
//! is JSON in, JSON out, deliberately:
//!
//!   - The JSON is upstream's run entry shape, so a run the desktop
//!     host writes is a run upstream would have written.
//!   - The rules stay in Zig. The host does not re-implement a single
//!     one of them, so the host cannot drift from upstream.
//!   - The answers are JSON, so the host can show them, log them, or
//!     hand them to a model without knowing the engine's internals.
//!
//! Every answer is a heap block the caller frees with
//! `hundredx_free`, and failure is reported through a status code
//! rather than a null pointer, so a caller never has to guess whether
//! a null is an error or an empty answer.
//!
//! There is no state between calls. Every function is reentrant: the
//! host may call from several threads at once and the calls do not
//! see each other.

const std = @import("std");
const entry_mod = @import("entry.zig");
const message = @import("message.zig");
const verify = @import("verify.zig");
const look_first = @import("look-first.zig");
const ledger_mod = @import("ledger.zig");

/// The status codes every entry point returns.
pub const Status = enum(c_int) {
    /// The call succeeded.
    ok = 0,
    /// The input was not JSON, or did not have the shape an entry has.
    bad_input = 1,
    /// The engine ran out of memory.
    out_of_memory = 2,
    /// The engine failed in a way the caller cannot fix.
    failed = 3,
};

/// The largest entry the engine reads.
///
/// A run entry is a small JSON document. The limit is generous, and
/// it is enforced rather than assumed: a host that hands over a
/// gigabyte gets a refusal instead of an out-of-memory kill.
pub const MAX_ENTRY_BYTES: usize = 8 * 1024 * 1024;

/// The largest answer the engine writes.
///
/// The final message is bounded by the shape checker at thirty lines,
/// and the verifier's findings are bounded by the number of rules.
/// This limit is far above both and exists so a bug cannot make the
/// engine hand back an unbounded allocation.
pub const MAX_ANSWER_BYTES: usize = 8 * 1024 * 1024;

/// The answer block a call returns.
///
/// The bytes are owned by the caller, who frees them with
/// `hundredx_free`. A zero length means an empty answer, which is
/// different from a failure: the status says which.
pub const Answer = extern struct {
    /// The bytes of the answer, or null when there are none.
    bytes: ?[*]u8,
    /// How many bytes the answer holds.
    len: usize,
};

/// The workspace a call works in.
///
/// One of these is made per call and freed at the end, so the engine
/// keeps nothing between calls.
const Workspace = struct {
    /// The arena every temporary lives in.
    arena: std.heap.ArenaAllocator,

    fn init() Workspace {
        return .{ .arena = std.heap.ArenaAllocator.init(std.heap.page_allocator) };
    }

    fn deinit(self: *Workspace) void {
        self.arena.deinit();
    }

    fn allocator(self: *Workspace) std.mem.Allocator {
        return self.arena.allocator();
    }
};

/// Reads the entry and hands it to `body`.
///
/// The entry is parsed once and the parsed value is passed on, so a
/// caller that needs both the message and the verdict does not parse
/// the JSON twice.
fn withEntry(
    allocator: std.mem.Allocator,
    raw: []const u8,
    answer: *Answer,
    body: fn (allocator: std.mem.Allocator, entry: entry_mod.Entry, lists: *entry_mod.ContextLists) anyerror![]const u8,
) Status {
    if (raw.len == 0 or raw.len > MAX_ENTRY_BYTES) return .bad_input;

    const parsed = std.json.parseFromSlice(entry_mod.Entry, allocator, raw, .{
        .ignore_unknown_fields = true,
        .allocate = .alloc_always,
    }) catch |err| switch (err) {
        error.OutOfMemory => return .out_of_memory,
        else => return .bad_input,
    };
    defer parsed.deinit();

    var lists = entry_mod.ContextLists{};
    defer lists.deinit(allocator);

    const text = body(allocator, parsed.value, &lists) catch |err| switch (err) {
        error.OutOfMemory => return .out_of_memory,
        else => return .failed,
    };
    return publish(text, answer);
}

/// Copies the answer out of the workspace.
///
/// The copy is made with the page allocator, so it survives the
/// workspace's teardown and the caller frees it with `hundredx_free`.
fn publish(text: []const u8, answer: *Answer) Status {
    answer.* = .{ .bytes = null, .len = 0 };
    if (text.len == 0) return .ok;
    if (text.len > MAX_ANSWER_BYTES) return .failed;
    const bytes = std.heap.page_allocator.alloc(u8, text.len) catch return .out_of_memory;
    @memcpy(bytes, text);
    answer.bytes = bytes.ptr;
    answer.len = text.len;
    return .ok;
}

/// The final message for a run entry.
///
/// This is upstream's `chatSummary`, unchanged: the same rules, the
/// same words, the same order. The parity harness proves the two
/// agree over a corpus, so a host that reads the message here reads
/// the message upstream would print.
pub export fn hundredx_final_message(raw: [*]const u8, len: usize, answer: *Answer) Status {
    var workspace = Workspace.init();
    defer workspace.deinit();
    const allocator = workspace.allocator();

    const input = raw[0..len];
    const body = struct {
        fn build(
            alloc: std.mem.Allocator,
            entry: entry_mod.Entry,
            lists: *entry_mod.ContextLists,
        ) anyerror![]const u8 {
            const run = entry_mod.toRun(alloc, entry, lists);
            return message.chatSummary(alloc, run);
        }
    }.build;

    return withEntry(allocator, input, answer, body);
}

/// The verifier's verdict for a run entry.
///
/// The answer is a JSON object: `{"errors": [...], "warnings": [...]}`.
/// Errors stop a run finishing; warnings are the owner's call.
pub export fn hundredx_verify(raw: [*]const u8, len: usize, answer: *Answer) Status {
    var workspace = Workspace.init();
    defer workspace.deinit();
    const allocator = workspace.allocator();

    const input = raw[0..len];
    const body = struct {
        fn build(
            alloc: std.mem.Allocator,
            entry: entry_mod.Entry,
            lists: *entry_mod.ContextLists,
        ) anyerror![]const u8 {
            const state = entry_mod.toRunState(entry);
            const context = try entry_mod.toVerifyContext(alloc, entry, lists);
            const verdict = try verify.validateRun(alloc, state, context);
            defer verdict.deinit(alloc);

            var out = std.ArrayList(u8).empty;
            try out.appendSlice(alloc, "{\"errors\":[");
            try appendStrings(alloc, &out, verdict.errors);
            try out.appendSlice(alloc, "],\"warnings\":[");
            try appendStrings(alloc, &out, verdict.warnings);
            try out.appendSlice(alloc, "]}");
            return out.items;
        }
    }.build;

    return withEntry(allocator, input, answer, body);
}

/// The look-first alerts for a run entry.
///
/// Upstream's `lookFirst` is the run's own advice: what to know
/// before the good news, worst first. The answer is a JSON array of
/// `{"kind": ..., "text": ...}`.
pub export fn hundredx_look_first(raw: [*]const u8, len: usize, answer: *Answer) Status {
    var workspace = Workspace.init();
    defer workspace.deinit();
    const allocator = workspace.allocator();

    const input = raw[0..len];
    const body = struct {
        fn build(
            alloc: std.mem.Allocator,
            entry: entry_mod.Entry,
            lists: *entry_mod.ContextLists,
        ) anyerror![]const u8 {
            const run = entry_mod.toRun(alloc, entry, lists);
            const alerts = try look_first.lookFirst(alloc, run);
            defer look_first.freeAlerts(alloc, alerts);

            var out = std.ArrayList(u8).empty;
            try out.appendSlice(alloc, "[");
            for (alerts, 0..) |alert, index| {
                if (index > 0) try out.appendSlice(alloc, ",");
                try out.appendSlice(alloc, "{\"kind\":");
                try appendJsonString(alloc, &out, alert.kind);
                try out.appendSlice(alloc, ",\"text\":");
                try appendJsonString(alloc, &out, alert.text);
                try out.appendSlice(alloc, "}");
            }
            try out.appendSlice(alloc, "]");
            return out.items;
        }
    }.build;

    return withEntry(allocator, input, answer, body);
}

/// Whether an evidence pointer points at something a reader can check.
///
/// Upstream's `pointsAtSomething`, unchanged. The answer is `1` or
/// `0`, so the caller does not have to parse anything.
pub export fn hundredx_evidence_points_at_something(raw: [*]const u8, len: usize) c_int {
    const input = raw[0..len];
    return if (ledger_mod.pointsAtSomething(input)) 1 else 0;
}

/// The engine's version, as a NUL-terminated string.
///
/// The caller owns the pointer and frees it with `hundredx_free`.
pub export fn hundredx_version() [*:0]const u8 {
    return "hundredx/1.0.0";
}

/// Frees a block the engine handed back.
///
/// Every answer comes from here, so the host has one way to release
/// engine memory.
pub export fn hundredx_free(bytes: [*]u8, len: usize) void {
    if (len == 0) return;
    std.heap.page_allocator.free(bytes[0..len]);
}

/// Appends a JSON array of strings.
fn appendStrings(allocator: std.mem.Allocator, out: *std.ArrayList(u8), items: []const []const u8) !void {
    for (items, 0..) |item, index| {
        if (index > 0) try out.appendSlice(allocator, ",");
        try appendJsonString(allocator, out, item);
    }
}

/// Appends a JSON string.
///
/// The escaping is the JSON one: a quote, a backslash and every
/// control character below 0x20 are escaped, and the rest are written
/// as they are. The engine's own text is UTF-8, and a UTF-8 byte
/// above 0x7f is never a control character, so the bytes can go out
/// unchanged.
fn appendJsonString(allocator: std.mem.Allocator, out: *std.ArrayList(u8), text: []const u8) !void {
    try out.append(allocator, '"');
    for (text) |c| {
        switch (c) {
            '"' => try out.appendSlice(allocator, "\\\""),
            '\\' => try out.appendSlice(allocator, "\\\\"),
            '\n' => try out.appendSlice(allocator, "\\n"),
            '\r' => try out.appendSlice(allocator, "\\r"),
            '\t' => try out.appendSlice(allocator, "\\t"),
            0x08 => try out.appendSlice(allocator, "\\b"),
            0x0c => try out.appendSlice(allocator, "\\f"),
            else => {
                if (c < 0x20) {
                    var buffer: [6]u8 = undefined;
                    const written = try std.fmt.bufPrint(&buffer, "\\u{x:0>4}", .{c});
                    try out.appendSlice(allocator, written);
                } else {
                    try out.append(allocator, c);
                }
            },
        }
    }
    try out.append(allocator, '"');
}

test "the answer is JSON with the messages in it" {
    var out = std.ArrayList(u8).empty;
    defer out.deinit(std.testing.allocator);
    try appendStrings(std.testing.allocator, &out, &.{ "a\"b", "c\nd" });
    // The brackets belong to the caller: this helper writes the items.
    try std.testing.expectEqualStrings("\"a\\\"b\",\"c\\nd\"", out.items);
}

test "a control character is escaped" {
    var out = std.ArrayList(u8).empty;
    defer out.deinit(std.testing.allocator);
    try appendJsonString(std.testing.allocator, &out, "a\x01b");
    try std.testing.expectEqualStrings("\"a\\u0001b\"", out.items);
}

test "an empty entry is refused" {
    const empty: [0]u8 = .{};
    var answer = Answer{ .bytes = null, .len = 0 };
    try std.testing.expectEqual(
        Status.bad_input,
        hundredx_final_message(&empty, 0, &answer),
    );
    try std.testing.expect(answer.bytes == null);
}

test "the evidence rule answers for a pointer" {
    const text = "shots/final";
    try std.testing.expectEqual(
        @as(c_int, 1),
        hundredx_evidence_points_at_something(text.ptr, text.len),
    );
    const blank = "   ";
    try std.testing.expectEqual(
        @as(c_int, 0),
        hundredx_evidence_points_at_something(blank.ptr, blank.len),
    );
}

test "the final message is the engine's own" {
    const raw =
        \\{"title":"Glow","verdict":"ship","verdictWhy":"because","moment":"it works"}
    ;
    var answer = Answer{ .bytes = null, .len = 0 };
    const status = hundredx_final_message(raw.ptr, raw.len, &answer);
    try std.testing.expectEqual(Status.ok, status);
    defer if (answer.bytes) |bytes| hundredx_free(bytes, answer.len);
    try std.testing.expect(answer.len > 0);
    // The verdict is on line one, after the title.
    try std.testing.expect(std.mem.startsWith(u8, answer.bytes.?[0..answer.len], "Glow: ready to ship"));
}

test "the verifier answers in JSON" {
    const allocator = std.testing.allocator;
    const raw =
        \\{"title":"Glow","verdict":"ship"}
    ;
    var answer = Answer{ .bytes = null, .len = 0 };
    const status = hundredx_verify(raw.ptr, raw.len, &answer);
    try std.testing.expectEqual(Status.ok, status);
    defer if (answer.bytes) |bytes| hundredx_free(bytes, answer.len);

    const parsed = std.json.parseFromSlice(std.json.Value, allocator, answer.bytes.?[0..answer.len], .{}) catch {
        return error.NotJson;
    };
    defer parsed.deinit();
    try std.testing.expect(parsed.value.object.get("errors") != null);
    try std.testing.expect(parsed.value.object.get("warnings") != null);
}

test "the look-first alerts answer in JSON" {
    const allocator = std.testing.allocator;
    const raw =
        \\{"title":"Glow","verdict":"ship"}
    ;
    var answer = Answer{ .bytes = null, .len = 0 };
    const status = hundredx_look_first(raw.ptr, raw.len, &answer);
    try std.testing.expectEqual(Status.ok, status);
    defer if (answer.bytes) |bytes| hundredx_free(bytes, answer.len);

    const parsed = std.json.parseFromSlice(std.json.Value, allocator, answer.bytes.?[0..answer.len], .{}) catch {
        return error.NotJson;
    };
    defer parsed.deinit();
    try std.testing.expect(parsed.value == .array);
}

test "a bad entry is refused, not answered" {
    const raw = "this is not JSON";
    var answer = Answer{ .bytes = null, .len = 0 };
    try std.testing.expectEqual(
        Status.bad_input,
        hundredx_verify(raw.ptr, raw.len, &answer),
    );
    try std.testing.expect(answer.bytes == null);
}
