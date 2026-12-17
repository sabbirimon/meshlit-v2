//! What the owner has to know before the good news.
//!
//! This is a port of `lookFirst` in `lib/look-first.mjs`. The final
//! message opens with it, so a run that is not ready says why before
//! it says what it did.
//!
//! The order matters. A failed check is a fact, the judge's no is the
//! verdict the owner asked about, and a missing judge or check is only
//! the lack of proof. The list is in that order, because the first
//! thing on the line is the thing that matters most.
//!
//! A mockup is judged by nobody, by design, so it is the one run that
//! gets no "no judge looked at it".

const std = @import("std");
const model = @import("model.zig");

/// The judge's last word, when it said no.
pub const JUDGE_SAID_NO = "The judge said NOT ready to ship";
/// The judge never said.
pub const JUDGE_GAVE_NO_ANSWER = "The judge never said whether it is ready to ship";

/// One thing to know before the good news.
pub const Alert = struct {
    /// The kind, so a page can count runs by why they are on the list.
    kind: []const u8,
    /// The words the owner reads.
    text: []const u8,
};

/// The kinds of alert, in the order they matter.
pub const KINDS = [_][]const u8{
    "check-failed",
    "judge-no",
    "no-answer",
    "broken",
    "no-judge",
    "no-check",
};

/// A count of breaks is added up over every screen size, so on its own
/// 239 reads as a wreck when it can be a few breaks seen again at
/// each size.
fn brokenWords(allocator: std.mem.Allocator, matrix: model.Matrix) ![]const u8 {
    const things = try model.plural(matrix.totals.broken, "thing", allocator);
    defer allocator.free(things);
    if (matrix.viewports > 0) {
        const sizes = try model.plural(matrix.viewports, "screen size", allocator);
        defer allocator.free(sizes);
        return std.fmt.allocPrint(allocator, "{s} broken, counted across {s}", .{ things, sizes });
    }
    return std.fmt.allocPrint(allocator, "{s} broken at some screen sizes", .{things});
}

/// The things to know, in the order they matter.
///
/// The caller owns the list and the strings in it.
pub fn alertsOf(allocator: std.mem.Allocator, run: model.Run) ![]Alert {
    var items = std.ArrayList(Alert).empty;

    // A mockup has no check and no judge by design, and says so in
    // its review line, so those are not alarms for it.
    const mockup = std.mem.eql(u8, run.mode, "mockup");

    for (run.must_not_break) |check| {
        if (!std.mem.eql(u8, check.status, "fail")) continue;
        // The kind loses its hyphens and starts with a capital.
        const words = try model.spacedKind(allocator, check.kind);
        defer allocator.free(words);
        var buffer = std.ArrayList(u8).empty;
        defer buffer.deinit(allocator);
        try buffer.appendSlice(allocator, words);
        if (buffer.items.len > 0 and buffer.items[0] >= 'a' and buffer.items[0] <= 'z') {
            buffer.items[0] -= 'a' - 'A';
        }
        try items.append(allocator, .{
            .kind = "check-failed",
            .text = try std.fmt.allocPrint(allocator, "{s} check FAILED", .{buffer.items}),
        });
    }

    if (run.must_not_break.len == 0 and !mockup) {
        try items.append(allocator, .{
            .kind = "no-check",
            .text = try allocator.dupe(u8, "No check was recorded for the one thing that must not break"),
        });
    }

    if (run.matrix) |matrix| {
        if (matrix.totals.broken > 0) {
            try items.append(allocator, .{
                .kind = "broken",
                .text = try brokenWords(allocator, matrix),
            });
        }
    }

    if (!std.mem.eql(u8, run.review.status, "reviewed")) {
        if (!mockup) {
            try items.append(allocator, .{
                .kind = "no-judge",
                .text = try allocator.dupe(u8, "No judge looked at it"),
            });
        }
    } else if (run.review.rounds) |rounds| {
        if (rounds.last_ready) |ready| {
            if (!ready) {
                try items.append(allocator, .{
                    .kind = "judge-no",
                    .text = try allocator.dupe(u8, JUDGE_SAID_NO),
                });
            }
        } else {
            try items.append(allocator, .{
                .kind = "no-answer",
                .text = try allocator.dupe(u8, JUDGE_GAVE_NO_ANSWER),
            });
        }
    }

    return try items.toOwnedSlice(allocator);
}

/// Frees a list of alerts and the strings in it.
pub fn freeAlerts(allocator: std.mem.Allocator, items: []Alert) void {
    for (items) |item| allocator.free(item.text);
    allocator.free(items);
}

/// What the owner has to know before the good news.
///
/// Empty when nothing is wrong. The caller owns the list and the
/// strings in it, and frees them with `freeAlerts`.
pub fn lookFirst(allocator: std.mem.Allocator, run: model.Run) ![]Alert {
    return alertsOf(allocator, run);
}

/// The most serious reason a run is on the list, or null when nothing
/// is.
pub fn worstReason(allocator: std.mem.Allocator, run: model.Run) !?[]const u8 {
    const items = try alertsOf(allocator, run);
    defer freeAlerts(allocator, items);
    for (KINDS) |kind| {
        for (items) |item| {
            if (std.mem.eql(u8, item.kind, kind)) return kind;
        }
    }
    return null;
}

test "a run with nothing wrong has nothing to look at first" {
    const allocator = std.testing.allocator;
    const run = model.Run{
        .title = "Glow",
        .verdict = .ship,
        .review = .{ .status = "reviewed", .model = "opus", .rounds = .{ .held = 3, .planned = 3, .last_ready = true } },
        .must_not_break = &.{.{ .kind = "numbers", .status = "pass", .summary = "0 broken" }},
    };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    try std.testing.expectEqual(@as(usize, 0), alerts.len);
}

test "a missing check and a missing judge are both listed" {
    const allocator = std.testing.allocator;
    const run = model.Run{ .title = "Glow", .verdict = .ship };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    try std.testing.expectEqual(@as(usize, 2), alerts.len);
    try std.testing.expectEqualStrings(
        "No check was recorded for the one thing that must not break",
        alerts[0].text,
    );
    try std.testing.expectEqualStrings("No judge looked at it", alerts[1].text);
}

test "a mockup is not alarmed about its missing judge" {
    const allocator = std.testing.allocator;
    const run = model.Run{ .title = "Glow", .verdict = .ship, .mode = "mockup" };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    // Only the missing check is left, and a mockup has none by design
    // either, so the list is empty.
    try std.testing.expectEqual(@as(usize, 0), alerts.len);
}

test "a failed check comes first" {
    const allocator = std.testing.allocator;
    const run = model.Run{
        .title = "Glow",
        .verdict = .ship,
        .must_not_break = &.{.{ .kind = "screen-sizes", .status = "fail", .summary = "3 broken" }},
        .review = .{ .status = "reviewed", .model = "opus" },
    };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    try std.testing.expectEqual(@as(usize, 1), alerts.len);
    try std.testing.expectEqualStrings("Screen sizes check FAILED", alerts[0].text);
}

test "a judge that said no is named" {
    const allocator = std.testing.allocator;
    const run = model.Run{
        .title = "Glow",
        .verdict = .dud,
        .must_not_break = &.{.{ .kind = "numbers", .status = "pass", .summary = "0 broken" }},
        .review = .{ .status = "reviewed", .model = "opus", .rounds = .{ .held = 3, .planned = 3, .last_ready = false } },
    };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    try std.testing.expectEqual(@as(usize, 1), alerts.len);
    try std.testing.expectEqualStrings(JUDGE_SAID_NO, alerts[0].text);
}

test "a judge that never said is named" {
    const allocator = std.testing.allocator;
    const run = model.Run{
        .title = "Glow",
        .verdict = .ship,
        .must_not_break = &.{.{ .kind = "numbers", .status = "pass", .summary = "0 broken" }},
        .review = .{ .status = "reviewed", .model = "opus", .rounds = .{ .held = 1, .planned = 3 } },
    };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    try std.testing.expectEqual(@as(usize, 1), alerts.len);
    try std.testing.expectEqualStrings(JUDGE_GAVE_NO_ANSWER, alerts[0].text);
}

test "broken screens are counted across the sizes" {
    const allocator = std.testing.allocator;
    const run = model.Run{
        .title = "Glow",
        .verdict = .ship,
        .must_not_break = &.{.{ .kind = "numbers", .status = "pass", .summary = "0 broken" }},
        .review = .{ .status = "reviewed", .model = "opus", .rounds = .{ .held = 3, .planned = 3, .last_ready = true } },
        .matrix = .{ .viewports = 15, .examined = 148, .totals = .{ .broken = 239, .weak = 0 } },
    };
    const alerts = try lookFirst(allocator, run);
    defer freeAlerts(allocator, alerts);
    try std.testing.expectEqual(@as(usize, 1), alerts.len);
    try std.testing.expectEqualStrings(
        "239 things broken, counted across 15 screen sizes",
        alerts[0].text,
    );
}
