//! The run state as the final message sees it.
//!
//! This is the data model behind `lib/report.mjs`'s `chatSummary` and
//! `lib/finish.mjs`'s refusal checks, ported to Zig. The field names
//! mirror the upstream run entry so the differential parity harness
//! can compare the two implementations directly.
//!
//! Every field is optional in the sense that "absent" and "present
//! but empty" are different states. Upstream distinguishes them, and
//! so does this: a list that was never set is `null`, a list that was
//! set to nothing is `[]`. The final message treats them the same
//! way, but the verifier does not.

const std = @import("std");

/// The verdict a stage reached.
pub const Verdict = enum {
    /// Ready to ship.
    ship,
    /// Needs work.
    dud,
    /// Neither; the literal verdict string is used as-is.
    other,

    /// The phrase the final message puts on line 1.
    pub fn say(self: Verdict) []const u8 {
        return switch (self) {
            .ship => "ready to ship",
            .dud => "needs work",
            .other => "",
        };
    }
};

/// One must-not-break check.
pub const Check = struct {
    /// The check kind: one lowercase word, hyphens allowed.
    kind: []const u8,
    /// `pass`, `fail` or `skipped`.
    status: []const u8,
    /// The result in numbers, or the reason it was skipped.
    summary: []const u8,
    /// The sentence the status line uses, e.g. "passed".
    ///
    /// Upstream computes this from the status, so a run that carries
    /// its own sentence gets the port's word when it disagrees. The
    /// sentence is kept for a check whose status is not one of the
    /// three upstream knows.
    sentence: []const u8 = "",
};

/// The words a check's status gives.
///
/// Upstream's `checkWords`. The kind loses its hyphens, because the
/// report says "screen sizes" and not "screen-sizes", and the outcome
/// is the status in the past tense.
pub fn checkOutcome(status: []const u8) []const u8 {
    if (std.mem.eql(u8, status, "pass")) return "passed";
    if (std.mem.eql(u8, status, "fail")) return "FAILED";
    if (std.mem.eql(u8, status, "skipped")) return "skipped";
    if (std.mem.trim(u8, status, " \t\r\n").len > 0) return status;
    return "unknown";
}

/// The words a check's status gives, as a sentence.
///
/// Upstream capitalises the first letter: `Passed`, `FAILED`.
pub fn checkSentence(allocator: std.mem.Allocator, status: []const u8) ![]const u8 {
    const outcome = checkOutcome(status);
    if (outcome.len == 0) return outcome;
    const first = outcome[0];
    if (first < 'a' or first > 'z') return outcome;
    const out = try allocator.alloc(u8, outcome.len);
    @memcpy(out, outcome);
    out[0] = first - ('a' - 'A');
    return out;
}

/// A reason the run is not ready to ship.
pub const Reason = struct {
    /// The one-line title.
    title: []const u8,
    /// The detail after the title.
    after: []const u8 = "",
    /// The state the reason belongs to.
    state: []const u8 = "",
};

/// The judge rounds.
pub const Rounds = struct {
    /// Rounds held.
    held: u32 = 0,
    /// Rounds planned.
    planned: u32 = 0,
    /// The things the judge looked at.
    lenses: []const []const u8 = &.{},
    /// The usual number of rounds for this project, when lower.
    usual: ?u32 = null,
    /// `true` when the judge said ready, `false` when not, `null` when
    /// the judge never said.
    last_ready: ?bool = null,
    /// Why the judge said no.
    why: []const Reason = &.{},
};

/// The review a run went through.
pub const Review = struct {
    /// `reviewed` or `unreviewed`.
    status: []const u8 = "unreviewed",
    /// The model that judged.
    model: []const u8 = "",
    /// The note on an unreviewed run.
    note: []const u8 = "",
    /// Findings flagged.
    flags: u32 = 0,
    /// Findings fixed.
    fixed: u32 = 0,
    /// Findings rejected.
    rejected: u32 = 0,
    /// Findings deferred.
    deferred: u32 = 0,
    /// The judge was the model that built the run.
    same_as_builder: bool = false,
    /// A solo run, so no other model looked.
    solo: bool = false,
    /// The rounds.
    rounds: ?Rounds = null,
};

/// The screen-size matrix.
pub const Matrix = struct {
    /// Viewports checked.
    viewports: u32 = 0,
    /// Elements examined.
    examined: u32 = 0,
    /// What the screens measured.
    totals: Totals = .{},
};

/// The totals of a screen-size matrix.
pub const Totals = struct {
    /// Broken findings.
    broken: u32 = 0,
    /// Weak findings.
    weak: u32 = 0,
};

/// The work a run did.
pub const Work = struct {
    /// Minutes spent.
    minutes: u32 = 0,
    /// Minutes asked for.
    total_minutes: u32 = 0,
    /// Rounds run.
    rounds: u32 = 0,
    /// Why it stopped early, when it did.
    stopped_early: ?[]const u8 = null,
};

/// The asks a run carries.
pub const Asks = struct {
    /// Asks total.
    total: u32 = 0,
    /// Asks closed.
    closed: u32 = 0,
};

/// A run, as the final message sees it.
pub const Run = struct {
    /// The run mode: `normal`, `mockup` or `solo`.
    ///
    /// A mockup is judged by nobody by design, so it may say UNREVIEWED
    /// without anyone having looked.
    mode: []const u8 = "normal",
    /// The project title.
    title: []const u8 = "",
    /// The verdict.
    verdict: Verdict = .other,
    /// The literal verdict, when it is not `ship` or `dud`.
    verdict_text: []const u8 = "",
    /// Why the verdict.
    verdict_why: []const u8 = "",
    /// The moment: the one sentence that makes someone say yes.
    moment: []const u8 = "",
    /// The run command.
    run_cmd: []const u8 = "",
    /// The address to open.
    url: ?[]const u8 = null,
    /// The try-first steps.
    try_first: []const []const u8 = &.{},
    /// The must-not-break checks.
    must_not_break: []const Check = &.{},
    /// The review.
    review: Review = .{},
    /// The screen-size matrix.
    matrix: ?Matrix = null,
    /// Why the matrix was skipped.
    matrix_skipped: ?[]const u8 = null,
    /// The asks.
    asks: Asks = .{},
    /// The work.
    work: ?Work = null,
    /// The next likely asks.
    next_asks: []const []const u8 = &.{},
    /// The run folder, for the report link.
    path: []const u8 = "",
};

/// The number of reasons shown before the rest is summarised.
pub const SHOWN: usize = 3;

/// The verdict phrase, matching upstream's `verdictSay`.
pub fn verdictSay(verdict: Verdict, verdict_text: []const u8) []const u8 {
    return switch (verdict) {
        .ship => "ready to ship",
        .dud => "needs work",
        .other => verdict_text,
    };
}

/// A trailing period is dropped, because the line adds its own.
pub fn bare(text: ?[]const u8) []const u8 {
    const value = text orelse return "";
    var end = value.len;
    const trimmed = std.mem.trim(u8, value, " \t\r\n");
    end = trimmed.len;
    if (end > 0 and trimmed[end - 1] == '.') end -= 1;
    return trimmed[0..end];
}

/// `count word`, pluralised: `1 round`, `2 rounds`.
pub fn plural(count: u32, word: []const u8, allocator: std.mem.Allocator) ![]const u8 {
    if (count == 1) return std.fmt.allocPrint(allocator, "{d} {s}", .{ count, word });
    return std.fmt.allocPrint(allocator, "{d} {s}s", .{ count, word });
}

/// A check kind with its hyphens turned into spaces.
///
/// Upstream's `checkWords`: the report says "screen sizes" and not
/// "screen-sizes", because the kind names a thing and the report
/// reads as a sentence.
pub fn spacedKind(allocator: std.mem.Allocator, kind: []const u8) ![]const u8 {
    if (std.mem.trim(u8, kind, " \t\r\n").len == 0) {
        return try allocator.dupe(u8, "check");
    }
    const out = try allocator.alloc(u8, kind.len);
    for (kind, 0..) |c, index| {
        out[index] = if (c == '-') ' ' else c;
    }
    return out;
}

/// A list joined the way a sentence reads: `a`, `a and b`, `a, b and c`.
pub fn listed(items: []const []const u8, allocator: std.mem.Allocator) ![]const u8 {
    if (items.len == 0) return try allocator.alloc(u8, 0);
    if (items.len == 1) return try allocator.dupe(u8, items[0]);
    var out = std.ArrayList(u8).empty;
    for (items[0 .. items.len - 1], 0..) |item, index| {
        if (index > 0) try out.appendSlice(allocator, ", ");
        try out.appendSlice(allocator, item);
    }
    try out.appendSlice(allocator, " and ");
    try out.appendSlice(allocator, items[items.len - 1]);
    return try out.toOwnedSlice(allocator);
}

test "bare drops one trailing period and trims" {
    try std.testing.expectEqualStrings("", bare(null));
    try std.testing.expectEqualStrings("", bare("   "));
    try std.testing.expectEqualStrings("hello", bare("hello."));
    try std.testing.expectEqualStrings("hello", bare("  hello.  "));
    try std.testing.expectEqualStrings("hello.", bare("hello.."));
    try std.testing.expectEqualStrings("hello", bare("hello"));
}

test "plural matches upstream" {
    const allocator = std.testing.allocator;
    const one = try plural(1, "round", allocator);
    defer allocator.free(one);
    const none = try plural(0, "round", allocator);
    defer allocator.free(none);
    const two = try plural(2, "round", allocator);
    defer allocator.free(two);
    try std.testing.expectEqualStrings("1 round", one);
    try std.testing.expectEqualStrings("0 rounds", none);
    try std.testing.expectEqualStrings("2 rounds", two);
}

test "listed reads as a sentence" {
    const allocator = std.testing.allocator;
    const empty = try listed(&.{}, allocator);
    defer allocator.free(empty);
    const one = try listed(&.{"a"}, allocator);
    defer allocator.free(one);
    const two = try listed(&.{ "a", "b" }, allocator);
    defer allocator.free(two);
    const three = try listed(&.{ "a", "b", "c" }, allocator);
    defer allocator.free(three);
    try std.testing.expectEqualStrings("", empty);
    try std.testing.expectEqualStrings("a", one);
    try std.testing.expectEqualStrings("a and b", two);
    try std.testing.expectEqualStrings("a, b and c", three);
}
