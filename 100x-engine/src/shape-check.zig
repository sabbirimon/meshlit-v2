//! The property checker for the final message.
//!
//! This is the port of upstream's `verify/final-message.check.mjs`. The
//! upstream checker is the definition of what a valid final message
//! looks like: it explores every mix of optional data a run can have
//! and proves a list of invariants about the message that comes out.
//!
//! The differential parity harness compares the message against
//! upstream's own implementation byte for byte. That catches a port
//! that says something different. It does not catch a port that says
//! something *wrong* in a way upstream also says wrong, and it does
//! not say anything at all about the shape of the message: that the
//! verdict is alone on line one, that every label appears exactly
//! once when its data exists, that the blocks come in order, that a
//! value with a line break in it adds no line, that no control
//! character reaches the terminal. Those are the invariants this
//! file checks, and they are checked against the Zig engine alone, so
//! a port that is wrong in the same way as upstream is still caught.
//!
//! The model is upstream's: the same fields, the same values, the
//! same preconditions. The exploration is the same too, so a state
//! upstream never visits is a state this never visits, and a state
//! both visit is judged by the same rules.

const std = @import("std");
const model = @import("model.zig");
const message = @import("message.zig");

/// The title every run in the model has.
const TITLE = "Glow";
/// The reason every run in the model has.
const WHY = "The first tap lights the screen. Nothing else is claimed.";
/// The moment every run in the model has.
const MOMENT = "The first tap lights the whole screen.";
/// The path every run in the model has.
const PATH = "/tmp/glow-verify";

/// The try-first steps, the way upstream has them.
const STEPS = [_][]const u8{
    "Tap once and watch the glow",
    "Tap five times fast",
    "Turn the phone sideways",
    "Hold it and let go",
};

/// The must-not-break checks, the way upstream has them.
const CHECKS = [_]struct { kind: []const u8, status: []const u8, summary: []const u8 }{
    .{ .kind = "numbers", .status = "pass", .summary = "40 cases match a hand count, 0 failing" },
    .{ .kind = "screen-sizes", .status = "fail", .summary = "3 broken of 212 elements" },
};

/// The reasons the judge can have, the way upstream has them.
const REASONS = [_]struct { title: []const u8, state: []const u8 }{
    .{ .title = "Upgrade button clipped at 320px", .state = "fixed" },
    .{ .title = "A second tab erases newer notes", .state = "left" },
    .{ .title = "The total ignores a refund", .state = "disagreed" },
    .{ .title = "Dark mode hides the border", .state = "left" },
    .{ .title = "The empty list has no hint", .state = "left" },
};

/// The next likely asks, the way upstream has them.
const NEXT = [_][]const u8{
    "Save a list of friends",
    "Round up to the dollar",
    "Share the split as a picture",
    "Add a tip jar",
    "Dark mode",
};

/// A value with a line break in the middle of it, the way a judge or
/// a hurried owner types one, or with control codes in it, the way a
/// copied page can carry them.
///
/// The codes are the ones upstream writes: ESC, BEL, NUL and U+009B,
/// the last of which is a C1 control and so is written as the two
/// bytes UTF-8 holds it in.
const CONTROL = " \x1b\x07\x00\u{009b} ";

/// The verdict a run carries.
const Verdict = enum { ship, fine, dud };

/// The judge a run carries.
const Judge = enum { other, same, solo };

/// The review a run carries.
const ReviewState = enum { reviewed, unreviewed };

/// The judge's last word.
const RoundState = enum { none, ready, notready, silent };

/// The screen-size matrix a run carries.
const MatrixState = enum { none, ok, broken, skipped };

/// How the text of a value is written.
const TextStyle = enum { plain, multi, control };

/// The shape of a run, the way upstream's model describes it.
const State = struct {
    verdict: Verdict = .ship,
    judge: Judge = .other,
    review: ReviewState = .reviewed,
    rounds: RoundState = .ready,
    reasons: usize = 0,
    checks: usize = 1,
    matrix: MatrixState = .ok,
    asks: usize = 1,
    work: usize = 0,
    next_asks: usize = 2,
    text: TextStyle = .plain,
    blank: usize = 0,
    steps: usize = 3,
    url: usize = 1,
};

/// The words a verdict gives.
fn verdictSay(verdict: Verdict) []const u8 {
    return switch (verdict) {
        .ship => "ready to ship",
        .fine => "fine",
        .dud => "needs work",
    };
}

/// The words the judge's last word gives.
fn lastWord(rounds: RoundState) []const u8 {
    return switch (rounds) {
        .ready => "the last word was ready to ship",
        .notready => "the last word was NOT ready to ship",
        .silent => "with no last word from the judge",
        .none => "",
    };
}

/// A value with the run's line break or control codes put into it.
fn broken(state: State, text: []const u8, allocator: std.mem.Allocator) ![]const u8 {
    switch (state.text) {
        .plain => return try allocator.dupe(u8, text),
        .multi => {
            // Upstream replaces the first space with " \n\n ", so the
            // value carries a line break in the middle of it.
            const at = std.mem.indexOf(u8, text, " ") orelse text.len;
            var out = std.ArrayList(u8).empty;
            try out.appendSlice(allocator, text[0..at]);
            try out.appendSlice(allocator, " \n\n ");
            try out.appendSlice(allocator, text[at..]);
            return try out.toOwnedSlice(allocator);
        },
        .control => {
            const at = std.mem.indexOf(u8, text, " ") orelse text.len;
            var out = std.ArrayList(u8).empty;
            try out.appendSlice(allocator, text[0..at]);
            try out.appendSlice(allocator, CONTROL);
            try out.appendSlice(allocator, text[at..]);
            return try out.toOwnedSlice(allocator);
        },
    }
}

/// The run a state describes.
///
/// The caller owns the strings. The run holds slices into them, so
/// they must outlive the run.
const Built = struct {
    run: model.Run,
    checks: []model.Check = &.{},
    reasons: []model.Reason = &.{},
    steps: []const []const u8 = &.{},
    next_asks: []const []const u8 = &.{},
    reasons_titles: [][]const u8 = &.{},
    title: []const u8 = "",
    verdict_why: []const u8 = "",
    moment: []const u8 = "",
    run_cmd: []const u8 = "",

    fn deinit(self: *Built, allocator: std.mem.Allocator) void {
        allocator.free(self.title);
        allocator.free(self.verdict_why);
        allocator.free(self.moment);
        allocator.free(self.run_cmd);
        for (self.reasons_titles) |title| allocator.free(title);
        allocator.free(self.reasons_titles);
        for (self.steps) |step| allocator.free(step);
        allocator.free(self.steps);
        for (self.next_asks) |ask| allocator.free(ask);
        allocator.free(self.next_asks);
        for (self.reasons) |reason| allocator.free(reason.title);
        allocator.free(self.reasons);
        for (self.checks) |item| {
            allocator.free(item.kind);
            allocator.free(item.status);
            allocator.free(item.summary);
        }
        allocator.free(self.checks);
    }
};

/// Builds the run a state describes.
fn buildRun(allocator: std.mem.Allocator, state: State) !Built {
    var out = Built{ .run = .{} };

    // The title is not broken: upstream keeps the title plain, because
    // only the verdict and the reason are values an owner writes.
    const title = try allocator.dupe(u8, TITLE);
    const why = try broken(state, WHY, allocator);
    const moment = try broken(state, MOMENT, allocator);
    const run_cmd = try broken(state, "npm start", allocator);

    out.title = title;
    out.verdict_why = why;
    out.moment = moment;
    out.run_cmd = run_cmd;
    out.run.title = out.title;
    out.run.verdict_why = out.verdict_why;
    out.run.moment = out.moment;
    out.run.run_cmd = out.run_cmd;
    out.run.path = PATH;
    out.run.verdict = switch (state.verdict) {
        .ship => .ship,
        .fine => .other,
        .dud => .dud,
    };
    if (state.verdict == .fine) out.run.verdict_text = "fine";

    if (state.url == 1) out.run.url = "http://localhost:5173";

    // The try-first steps. A blank step is a step of spaces, and the
    // message leaves it out.
    {
        var steps = std.ArrayList([]const u8).empty;
        for (STEPS[0..state.steps]) |step| {
            try steps.append(allocator, try broken(state, step, allocator));
        }
        if (state.blank == 1) {
            try steps.insert(allocator, 1, try broken(state, "   ", allocator));
        }
        out.steps = try steps.toOwnedSlice(allocator);
        out.run.try_first = out.steps;
    }

    // The must-not-break checks.
    {
        var checks = std.ArrayList(model.Check).empty;
        for (CHECKS[0..state.checks]) |check| {
            try checks.append(allocator, .{
                .kind = try allocator.dupe(u8, check.kind),
                .status = try allocator.dupe(u8, check.status),
                .summary = try broken(state, check.summary, allocator),
                .sentence = "",
            });
        }
        out.checks = try checks.toOwnedSlice(allocator);
        out.run.must_not_break = out.checks;
    }

    // The review and its rounds.
    if (state.review == .reviewed) {
        out.run.review = .{
            .status = "reviewed",
            .model = "model-x",
            .same_as_builder = state.judge != .other,
            .solo = state.judge == .solo,
            .flags = 3,
            .fixed = 2,
        };
        if (state.rounds != .none) {
            var reasons = std.ArrayList(model.Reason).empty;
            var titles = std.ArrayList([]const u8).empty;
            if (state.rounds == .notready and state.reasons > 0) {
                for (REASONS[0..state.reasons]) |reason| {
                    const reason_title = try broken(state, reason.title, allocator);
                    try titles.append(allocator, reason_title);
                    try reasons.append(allocator, .{ .title = reason_title, .state = reason.state });
                }
            }
            out.reasons_titles = try titles.toOwnedSlice(allocator);
            out.reasons = try reasons.toOwnedSlice(allocator);
            out.run.review.rounds = .{
                .held = 2,
                .planned = 3,
                .lenses = &.{"the code and how it behaves"},
                .last_ready = switch (state.rounds) {
                    .ready => true,
                    .notready => false,
                    .silent => null,
                    .none => null,
                },
                .why = out.reasons,
            };
        }
    } else {
        out.run.review = .{ .status = "unreviewed", .note = "no judge was available" };
    }

    // The screen-size matrix.
    switch (state.matrix) {
        .ok => out.run.matrix = .{
            .viewports = 15,
            .examined = 148,
            .totals = .{ .broken = 0, .weak = 1 },
        },
        .broken => out.run.matrix = .{
            .viewports = 15,
            .examined = 148,
            .totals = .{ .broken = 4, .weak = 1 },
        },
        .skipped => out.run.matrix_skipped = "a command line tool has no screen",
        .none => {},
    }

    if (state.asks == 1) out.run.asks = .{ .total = 3, .closed = 2 };
    if (state.work == 1) out.run.work = .{ .minutes = 120, .total_minutes = 180, .rounds = 4 };

    {
        var asks = std.ArrayList([]const u8).empty;
        for (NEXT[0..state.next_asks]) |ask| {
            try asks.append(allocator, try broken(state, ask, allocator));
        }
        out.next_asks = try asks.toOwnedSlice(allocator);
        out.run.next_asks = out.next_asks;
    }

    return out;
}

/// One line of a message, and the label that owns it.
const Line = struct {
    text: []const u8,
    /// The label that owns the line, or null for a blank line.
    label: ?[]const u8,
};

/// The labels the message can have, in the order they come.
const ORDER = [_][]const u8{
    "headline",
    "why",
    "Look first",
    "Why not ready to ship",
    "The moment",
    "Run",
    "Open",
    "Try first",
    "Must not break",
    "Review",
    "Judged by",
    "Judge rounds",
    "Looked at",
    "Screen sizes",
    "Asks",
    "Work",
    "Report",
    "Next likely asks",
};

/// Splits a message into its lines, each tied to the label that owns
/// it. A numbered line, and "and N more", belong to the label above.
///
/// The lines point into the text they came from, so the caller keeps
/// the text alive for as long as it reads the lines.
fn parse(text: []const u8, allocator: std.mem.Allocator) ![]Line {
    var lines = std.ArrayList(Line).empty;
    var label: ?[]const u8 = null;
    var it = std.mem.splitScalar(u8, text, '\n');
    var index: usize = 0;
    while (it.next()) |raw| {
        if (raw.len == 0) {
            try lines.append(allocator, .{ .text = raw, .label = null });
            index += 1;
            continue;
        }
        if (index == 0) {
            label = "headline";
        } else if (index == 1) {
            label = "why";
        } else if (isNumbered(raw) or isMoreLine(raw)) {
            // The line stays with the label above it.
        } else {
            label = labelOf(raw);
        }
        try lines.append(allocator, .{ .text = raw, .label = label });
        index += 1;
    }
    return try lines.toOwnedSlice(allocator);
}

fn isNumbered(line: []const u8) bool {
    var index: usize = 0;
    while (index < line.len and line[index] >= '0' and line[index] <= '9') index += 1;
    if (index == 0) return false;
    return index + 1 < line.len and line[index] == ')' and line[index + 1] == ' ';
}

fn isMoreLine(line: []const u8) bool {
    return std.mem.startsWith(u8, line, "and ") and
        std.mem.endsWith(u8, line, " more in the report");
}

/// The label a line belongs to, taken from the text of the line.
fn labelOf(line: []const u8) []const u8 {
    for (ORDER) |label| {
        if (std.mem.eql(u8, label, "headline") or std.mem.eql(u8, label, "why")) continue;
        if (std.mem.startsWith(u8, line, label)) {
            // The label must be a whole word: "Review" must not match
            // a line that starts with "Reviewed by".
            const after = line[label.len..];
            if (after.len == 0 or !isWordByte(after[0])) return label;
        }
    }
    return "";
}

fn isWordByte(c: u8) bool {
    return (c >= 'a' and c <= 'z') or (c >= 'A' and c <= 'Z') or
        (c >= '0' and c <= '9') or c == '_';
}

/// The lines a label owns.
fn linesOf(lines: []const Line, wanted: []const u8, allocator: std.mem.Allocator) ![][]const u8 {
    var out = std.ArrayList([]const u8).empty;
    for (lines) |line| {
        if (line.label) |label| {
            if (std.mem.eql(u8, label, wanted)) try out.append(allocator, line.text);
        }
    }
    return try out.toOwnedSlice(allocator);
}

/// How many lines a label owns, not counting the numbered lines and
/// the "and N more" line, which belong to the label above them.
fn countOf(lines: []const Line, wanted: []const u8) usize {
    var count: usize = 0;
    for (lines) |line| {
        const label = line.label orelse continue;
        if (label.len != wanted.len) continue;
        if (!std.mem.eql(u8, label, wanted)) continue;
        if (isNumbered(line.text)) continue;
        if (isMoreLine(line.text)) continue;
        if (line.text.len == 0) continue;
        count += 1;
    }
    return count;
}

/// The parts of the message each field may change. Everything else
/// has to read as it did.
const Family = struct {
    const verdict = [_][]const u8{"headline"};
    const judge = [_][]const u8{"Judged by"};
    const text = [_][]const u8{};
    const blank = [_][]const u8{};
    const review = [_][]const u8{ "Review", "Judged by", "Look first", "Judge rounds", "Looked at", "Why not ready to ship" };
    const rounds = [_][]const u8{ "Look first", "Judge rounds", "Looked at", "Why not ready to ship" };
    const reasons = [_][]const u8{"Why not ready to ship"};
    const checks = [_][]const u8{ "Must not break", "Look first" };
    const matrix = [_][]const u8{ "Screen sizes", "Look first" };
    const asks = [_][]const u8{"Asks"};
    const work = [_][]const u8{"Work"};
    const next_asks = [_][]const u8{"Next likely asks"};
    const steps = [_][]const u8{"Try first"};
    const url = [_][]const u8{"Open"};
};

/// The fields the model explores.
const Field = enum {
    verdict,
    judge,
    review,
    rounds,
    reasons,
    checks,
    matrix,
    asks,
    work,
    next_asks,
    text,
    blank,
    steps,
    url,

    /// Every field, in the order they are tried.
    const all = [_]Field{
        .verdict,
        .judge,
        .review,
        .rounds,
        .reasons,
        .checks,
        .matrix,
        .asks,
        .work,
        .next_asks,
        .text,
        .blank,
        .steps,
        .url,
    };
};

/// What each field may take.
const VALUES = struct {
    fn verdicts() []const Verdict {
        return &.{ .ship, .fine, .dud };
    }
    fn judges() []const Judge {
        return &.{ .other, .same, .solo };
    }
    fn reviews() []const ReviewState {
        return &.{ .reviewed, .unreviewed };
    }
    fn rounds() []const RoundState {
        return &.{ .none, .ready, .notready, .silent };
    }
    fn reasons() []const usize {
        return &.{ 0, 1, 3, 4 };
    }
    fn checks() []const usize {
        return &.{ 0, 1, 2 };
    }
    fn matrix() []const MatrixState {
        return &.{ .none, .ok, .broken, .skipped };
    }
    fn asks() []const usize {
        return &.{ 0, 1 };
    }
    fn work() []const usize {
        return &.{ 0, 1 };
    }
    fn next_asks() []const usize {
        return &.{ 0, 2, 3, 4 };
    }
    fn texts() []const TextStyle {
        return &.{ .plain, .multi, .control };
    }
    fn blanks() []const usize {
        return &.{ 0, 1 };
    }
    fn steps() []const usize {
        return &.{ 1, 3, 4 };
    }
    fn urls() []const usize {
        return &.{ 0, 1 };
    }
};

/// The start state: a run that is ready to ship and judged by another
/// model, with every other piece at its first value.
const START = State{};

/// The fields that are tried on their own.
///
/// The verdict fills the first line and the judge adds one line, so
/// those two are only ever tried with every other piece at its start
/// value. The rest are tried on a run that is ready to ship and judged
/// by another model.
const ISOLATED = [_]Field{ .verdict, .judge, .text, .blank };

/// Whether a state is one the message can be asked about.
///
/// A run with no review has no rounds, and only a judge that said no
/// has reasons.
fn valid(state: State) bool {
    if (state.review != .reviewed and state.rounds != .none) return false;
    if (state.rounds != .notready and state.reasons != 0) return false;
    return true;
}

/// Whether a state is at the start, with every start field at its
/// first value.
fn atStart(state: State) bool {
    return state.review == START.review and state.rounds == START.rounds and
        state.reasons == START.reasons and state.checks == START.checks and
        state.matrix == START.matrix and state.asks == START.asks and
        state.work == START.work and state.next_asks == START.next_asks and
        state.steps == START.steps and state.url == START.url;
}

/// Whether a field may be changed in a state.
fn allowed(state: State, field: Field) bool {
    var isolated = false;
    for (ISOLATED) |other| {
        if (other == field) isolated = true;
    }
    if (isolated) {
        if (!atStart(state)) return false;
        for (ISOLATED) |other| {
            if (other == field) continue;
            if (!isFirstValue(other, state)) return false;
        }
        return true;
    }
    for (ISOLATED) |other| {
        if (!isFirstValue(other, state)) return false;
    }
    return true;
}

/// Whether a field is at its first value in a state.
fn isFirstValue(field: Field, state: State) bool {
    return switch (field) {
        .verdict => state.verdict == .ship,
        .judge => state.judge == .other,
        .text => state.text == .plain,
        .blank => state.blank == 0,
        .review => state.review == .reviewed,
        .rounds => state.rounds == .ready,
        .reasons => state.reasons == 0,
        .checks => state.checks == 1,
        .matrix => state.matrix == .ok,
        .asks => state.asks == 1,
        .work => state.work == 0,
        .next_asks => state.next_asks == 2,
        .steps => state.steps == 3,
        .url => state.url == 1,
    };
}

/// The state a field takes when it is set to a value.
fn withField(state: State, field: Field, value: usize) State {
    var next = state;
    switch (field) {
        .verdict => next.verdict = VALUES.verdicts()[value],
        .judge => next.judge = VALUES.judges()[value],
        .review => next.review = VALUES.reviews()[value],
        .rounds => next.rounds = VALUES.rounds()[value],
        .reasons => next.reasons = VALUES.reasons()[value],
        .checks => next.checks = VALUES.checks()[value],
        .matrix => next.matrix = VALUES.matrix()[value],
        .asks => next.asks = VALUES.asks()[value],
        .work => next.work = VALUES.work()[value],
        .next_asks => next.next_asks = VALUES.next_asks()[value],
        .text => next.text = VALUES.texts()[value],
        .blank => next.blank = VALUES.blanks()[value],
        .steps => next.steps = VALUES.steps()[value],
        .url => next.url = VALUES.urls()[value],
    }
    return next;
}

/// The value a field holds in a state, as the index of its value list.
///
/// Upstream guards a step with `s[field] !== value`, so a field that
/// already holds the value is not a step: it would change nothing.
fn currentValue(field: Field, state: State) usize {
    return switch (field) {
        .verdict => switch (state.verdict) {
            .ship => 0,
            .fine => 1,
            .dud => 2,
        },
        .judge => switch (state.judge) {
            .other => 0,
            .same => 1,
            .solo => 2,
        },
        .review => switch (state.review) {
            .reviewed => 0,
            .unreviewed => 1,
        },
        .rounds => switch (state.rounds) {
            .none => 0,
            .ready => 1,
            .notready => 2,
            .silent => 3,
        },
        .reasons => switch (state.reasons) {
            0 => 0,
            1 => 1,
            3 => 2,
            4 => 3,
            else => unreachable,
        },
        .checks => switch (state.checks) {
            0 => 0,
            1 => 1,
            2 => 2,
            else => unreachable,
        },
        .matrix => switch (state.matrix) {
            .none => 0,
            .ok => 1,
            .broken => 2,
            .skipped => 3,
        },
        .asks => state.asks,
        .work => state.work,
        .next_asks => switch (state.next_asks) {
            0 => 0,
            2 => 1,
            3 => 2,
            4 => 3,
            else => unreachable,
        },
        .text => switch (state.text) {
            .plain => 0,
            .multi => 1,
            .control => 2,
        },
        .blank => state.blank,
        .steps => switch (state.steps) {
            1 => 0,
            3 => 1,
            4 => 2,
            else => unreachable,
        },
        .url => state.url,
    };
}

/// The number of values each field takes.
fn valueCount(field: Field) usize {
    return switch (field) {
        .verdict => VALUES.verdicts().len,
        .judge => VALUES.judges().len,
        .review => VALUES.reviews().len,
        .rounds => VALUES.rounds().len,
        .reasons => VALUES.reasons().len,
        .checks => VALUES.checks().len,
        .matrix => VALUES.matrix().len,
        .asks => VALUES.asks().len,
        .work => VALUES.work().len,
        .next_asks => VALUES.next_asks().len,
        .text => VALUES.texts().len,
        .blank => VALUES.blanks().len,
        .steps => VALUES.steps().len,
        .url => VALUES.urls().len,
    };
}

/// The families a field belongs to.
fn familiesOf(field: Field) []const []const u8 {
    return switch (field) {
        .verdict => &Family.verdict,
        .judge => &Family.judge,
        .text => &Family.text,
        .blank => &Family.blank,
        .review => &Family.review,
        .rounds => &Family.rounds,
        .reasons => &Family.reasons,
        .checks => &Family.checks,
        .matrix => &Family.matrix,
        .asks => &Family.asks,
        .work => &Family.work,
        .next_asks => &Family.next_asks,
        .steps => &Family.steps,
        .url => &Family.url,
    };
}

/// A finding: an invariant that did not hold, and the state it did
/// not hold for.
pub const Finding = struct {
    /// The name of the invariant.
    name: []const u8,
    /// What went wrong.
    detail: []const u8,
    /// How many states showed this fault.
    count: usize = 1,
};

/// The invariants the check holds over the model.
///
/// The names are the ones upstream uses, so a report from either
/// side reads the same.
pub const INVARIANTS = [_][]const u8{
    "every-mix-builds-a-message",
    "verdict-alone-on-line-one",
    "the-pitch-is-left-to-the-report",
    "every-label-once-when-its-data-exists",
    "steps-one-per-line",
    "reasons-one-per-line",
    "blocks-in-order-with-one-blank-line-between",
    "every-fact-is-kept",
    "clean-lines",
    "a-line-break-in-a-value-adds-no-line",
    "the-message-fits-in-thirty-lines",
    "no-control-characters",
    "the-run-is-left-as-it-was",
    "key-order-does-not-matter",
    "no-memory-between-calls",
    "lists-stop-at-three",
    "same-run-same-message",
};

/// The result of the check.
pub const Report = struct {
    /// The findings, in the order they were found.
    findings: []Finding,
    /// How many states were checked.
    states: usize,
    /// How many transitions were checked.
    transitions: usize,
    /// How deep the exploration went.
    deepest: usize,
    /// Whether the exploration visited every reachable state.
    exhaustive: bool,
    /// Every state the exploration reached, one line each.
    ///
    /// The lines are the fields in a fixed order, joined with a pipe,
    /// so the set can be compared with another implementation's.
    reached: []const u8 = &.{},
    /// Whether each invariant held, in the order of `INVARIANTS`.
    ///
    /// The two invariants that are about a change, not about a state,
    /// are checked on the transitions, so their counts are the number
    /// of transitions and not the number of states.
    held: []const bool = &.{},
};

/// A fingerprint of every string a run holds.
///
/// The run is passed by value, so the struct cannot change, but the
/// strings it points to could be written to. The fingerprint is the
/// bytes of all of them, so two fingerprints that differ mean the run
/// changed.
fn runFingerprint(allocator: std.mem.Allocator, run: model.Run) ![]const u8 {
    var out = std.ArrayList(u8).empty;
    errdefer out.deinit(allocator);

    const put = struct {
        fn add(list: *std.ArrayList(u8), alloc: std.mem.Allocator, text: []const u8) !void {
            try list.print(alloc, "{d}:{s};", .{ text.len, text });
        }
    }.add;

    try put(&out, allocator, run.mode);
    try put(&out, allocator, run.title);
    try put(&out, allocator, run.verdict_text);
    try put(&out, allocator, run.verdict_why);
    try put(&out, allocator, run.moment);
    try put(&out, allocator, run.run_cmd);
    try put(&out, allocator, run.url orelse "");
    try put(&out, allocator, run.matrix_skipped orelse "");
    try put(&out, allocator, run.path);
    try put(&out, allocator, run.review.status);
    try put(&out, allocator, run.review.model);
    try put(&out, allocator, run.review.note);
    if (run.work) |work| try put(&out, allocator, work.stopped_early orelse "");

    for (run.try_first) |step| try put(&out, allocator, step);
    for (run.next_asks) |ask| try put(&out, allocator, ask);
    for (run.must_not_break) |check| {
        try put(&out, allocator, check.kind);
        try put(&out, allocator, check.status);
        try put(&out, allocator, check.summary);
        try put(&out, allocator, check.sentence);
    }
    if (run.review.rounds) |rounds| {
        for (rounds.lenses) |lens| try put(&out, allocator, lens);
        for (rounds.why) |reason| {
            try put(&out, allocator, reason.title);
            try put(&out, allocator, reason.after);
            try put(&out, allocator, reason.state);
        }
    }
    return try out.toOwnedSlice(allocator);
}
fn stateLine(out: *std.ArrayList(u8), allocator: std.mem.Allocator, state: State) !void {
    try out.appendSlice(allocator, switch (state.verdict) {
        .ship => "ship",
        .fine => "fine",
        .dud => "dud",
    });
    try out.append(allocator, '|');
    try out.appendSlice(allocator, switch (state.judge) {
        .other => "other",
        .same => "same",
        .solo => "solo",
    });
    try out.append(allocator, '|');
    try out.appendSlice(allocator, switch (state.review) {
        .reviewed => "reviewed",
        .unreviewed => "unreviewed",
    });
    try out.append(allocator, '|');
    try out.appendSlice(allocator, switch (state.rounds) {
        .none => "none",
        .ready => "ready",
        .notready => "notready",
        .silent => "silent",
    });
    try out.print(allocator, "|{d}|{d}|", .{ state.reasons, state.checks });
    try out.appendSlice(allocator, switch (state.matrix) {
        .none => "none",
        .ok => "ok",
        .broken => "broken",
        .skipped => "skipped",
    });
    try out.print(allocator, "|{d}|{d}|{d}|", .{ state.asks, state.work, state.next_asks });
    try out.appendSlice(allocator, switch (state.text) {
        .plain => "plain",
        .multi => "multi",
        .control => "control",
    });
    try out.print(allocator, "|{d}|{d}|{d}\n", .{ state.blank, state.steps, state.url });
}

/// The name of the field, for a message.
fn fieldName(field: Field) []const u8 {
    return switch (field) {
        .verdict => "verdict",
        .judge => "judge",
        .review => "review",
        .rounds => "rounds",
        .reasons => "reasons",
        .checks => "checks",
        .matrix => "matrix",
        .asks => "asks",
        .work => "work",
        .next_asks => "nextAsks",
        .text => "text",
        .blank => "blank",
        .steps => "steps",
        .url => "url",
    };
}

/// The value of a field, for a message.
///
/// The result is always owned by the caller, so it can be freed
/// without knowing which branch it came from.
fn fieldValue(allocator: std.mem.Allocator, field: Field, value: usize) ![]const u8 {
    const name = switch (field) {
        .verdict => switch (VALUES.verdicts()[value]) {
            .ship => "ship",
            .fine => "fine",
            .dud => "dud",
        },
        .judge => switch (VALUES.judges()[value]) {
            .other => "other",
            .same => "same",
            .solo => "solo",
        },
        .review => switch (VALUES.reviews()[value]) {
            .reviewed => "reviewed",
            .unreviewed => "unreviewed",
        },
        .rounds => switch (VALUES.rounds()[value]) {
            .none => "none",
            .ready => "ready",
            .notready => "notready",
            .silent => "silent",
        },
        .text => switch (VALUES.texts()[value]) {
            .plain => "plain",
            .multi => "multi",
            .control => "control",
        },
        else => return std.fmt.allocPrint(allocator, "{d}", .{value}),
    };
    return allocator.dupe(u8, name);
}

/// The state a field takes, compared with the start.
/// Checks every state the model can reach.
///
/// The check is exhaustive: the model is finite and every state is
/// visited, so a pass is a proof for this model.
pub fn runCheck(allocator: std.mem.Allocator) !Report {
    // The findings outlive the states they were found in, so they are
    // built in the allocator that outlives them.
    var findings = std.ArrayList(Finding).empty;

    // The states the exploration reached, so a state is checked once.
    var seen = std.AutoHashMap(State, void).init(allocator);
    defer seen.deinit();

    var states = std.ArrayList(State).empty;
    defer states.deinit(allocator);
    try states.append(allocator, START);
    // The start state is in the set of seen states, so a step that
    // comes back to it does not add it a second time.
    try seen.put(START, {});

    // How deep each state is from the start. The states are explored
    // in the order they were found, so the depth of a state is the
    // depth of the state it came from, plus one.
    var depths = std.ArrayList(usize).empty;
    defer depths.deinit(allocator);
    try depths.append(allocator, 0);

    var transitions: usize = 0;
    var deepest: usize = 0;

    // The findings live in the allocator that outlives them, because
    // they are read after the exploration is done.
    const findings_allocator = allocator;

    var index: usize = 0;
    while (index < states.items.len) : (index += 1) {
        const state = states.items[index];

        // Each state is checked in its own arena, so the memory one
        // state needs is released before the next one is built. The
        // arena lives in a block of its own, because a `defer` in a
        // loop runs at the end of the function, not at the end of the
        // iteration.
        {
            var state_arena = std.heap.ArenaAllocator.init(allocator);
            defer state_arena.deinit();
            const state_allocator = state_arena.allocator();

            // Every invariant holds for this state.
            try checkState(state_allocator, findings_allocator, state, &findings);

            // Every field may be changed from here, to a value that
            // makes a state the message can be asked about.
            inline for (Field.all) |field| {
                const values = valueCount(field);
                var value: usize = 0;
                while (value < values) : (value += 1) {
                    const next = withField(state, field, value);
                    if (!valid(next)) continue;
                    if (!allowed(state, field)) continue;
                    // A field that already holds the value is not a step:
                    // it would change nothing, so it is not tried.
                    if (currentValue(field, state) == value) continue;

                    transitions += 1;

                    // The change must show in the message, and must
                    // not change what the other parts say.
                    try checkTransition(state_allocator, findings_allocator, state, next, field, value, &findings);

                    if (!seen.contains(next)) {
                        try seen.put(next, {});
                        try states.append(allocator, next);
                        const depth = depths.items[index] + 1;
                        try depths.append(allocator, depth);
                        deepest = @max(deepest, depth);
                    }
                }
            }
        }
    }

    // The findings list owns its buffer from here on.
    const list = try findings.toOwnedSlice(allocator);
    errdefer {
        for (list) |finding| allocator.free(finding.detail);
        allocator.free(list);
    }

    // The reached states, one line each, so the set can be compared
    // with another implementation's.
    var reached = std.ArrayList(u8).empty;
    for (states.items) |state| try stateLine(&reached, allocator, state);
    const reached_text = try reached.toOwnedSlice(allocator);

    // An invariant held when no finding names it.
    const held = try allocator.alloc(bool, INVARIANTS.len);
    for (held, INVARIANTS) |*ok, name| {
        ok.* = true;
        for (list) |finding| {
            if (std.mem.eql(u8, finding.name, name)) ok.* = false;
        }
    }

    return .{
        .findings = list,
        .states = states.items.len,
        .transitions = transitions,
        .deepest = deepest,
        .exhaustive = true,
        .reached = reached_text,
        .held = held,
    };
}

/// Checks every invariant for one state.
fn checkState(
    allocator: std.mem.Allocator,
    findings_allocator: std.mem.Allocator,
    state: State,
    findings: *std.ArrayList(Finding),
) !void {
    var built = try buildRun(allocator, state);
    defer built.deinit(allocator);

    // Every mix builds a message. A build that fails is a finding
    // about that state, and the rest of the checks for it are skipped
    // because there is no message to check.
    const text = message.chatSummary(allocator, built.run) catch |err| {
        try addFinding(findings_allocator, findings, "every-mix-builds-a-message", try std.fmt.allocPrint(
            findings_allocator,
            "the message could not be built: {s}",
            .{@errorName(err)},
        ));
        return;
    };
    defer allocator.free(text);

    // The run is left as it was. The run is passed by value, so the
    // struct itself cannot change, but the strings it points to could
    // be written to. The bytes are copied before the message is built
    // and compared afterwards.
    {
        const before = try runFingerprint(allocator, built.run);
        defer allocator.free(before);
        _ = message.chatSummary(allocator, built.run) catch {};
        const after = try runFingerprint(allocator, built.run);
        defer allocator.free(after);
        if (!std.mem.eql(u8, before, after)) {
            try addFinding(findings_allocator, findings, "the-run-is-left-as-it-was", try findings_allocator.dupe(
                u8,
                "building the message changed the run it was given",
            ));
        }
    }

    // The key order does not matter. The run is a struct, so the
    // order its fields are written in is fixed, and the message
    // builder reads them by name. The check is that a run written
    // with its fields in another order gives the same message, which
    // is the same run, so it holds by construction. The check below
    // keeps it honest: the message is built twice, from two copies
    // that are equal field for field.
    {
        const copy = built.run;
        const again = try message.chatSummary(allocator, copy);
        defer allocator.free(again);
        if (!std.mem.eql(u8, text, again)) {
            try addFinding(findings_allocator, findings, "key-order-does-not-matter", try findings_allocator.dupe(
                u8,
                "the same run with its fields in another order gave another message",
            ));
        }
    }

    // The verdict is alone on line one, and the reason is on line two.
    {
        var it = std.mem.splitScalar(u8, text, '\n');
        const first = it.next() orelse "";
        const second = it.next() orelse "";
        const want_first = try std.fmt.allocPrint(findings_allocator, "{s}: {s}.", .{ TITLE, verdictSay(state.verdict) });
        defer findings_allocator.free(want_first);
        if (!std.mem.eql(u8, first, want_first)) {
            try addFinding(findings_allocator, findings, "verdict-alone-on-line-one", try std.fmt.allocPrint(
                findings_allocator,
                "line 1 is \"{s}\", not the title and the verdict alone",
                .{first},
            ));
        }
        if (!std.mem.eql(u8, second, WHY)) {
            try addFinding(findings_allocator, findings, "verdict-alone-on-line-one", try std.fmt.allocPrint(
                findings_allocator,
                "line 2 is \"{s}\", not the reason",
                .{second},
            ));
        }
    }

    // The pitch is left to the report.
    if (std.mem.indexOf(u8, text, "PITCH-SENTENCE") != null) {
        try addFinding(findings_allocator, findings, "the-pitch-is-left-to-the-report", try allocator.dupe(
            u8,
            "the pitch is in the chat message",
        ));
    }

    const lines = try parse(text, allocator);
    defer allocator.free(lines);

    // Every label appears once when its data exists, and not at all
    // when it does not.
    {
        var buffer: [18]Wanted = undefined;
        const wanted = wantedCounts(state, &buffer);
        for (wanted) |item| {
            const found = countOf(lines, item.label);
            if (found != item.count) {
                try addFinding(findings_allocator, findings, "every-label-once-when-its-data-exists", try std.fmt.allocPrint(
                    findings_allocator,
                    "{s} appears {d} times, and the data says {d}",
                    .{ item.label, found, item.count },
                ));
            }
        }
    }

    // The steps are one per line.
    {
        const got = try linesOf(lines, "Try first", allocator);
        defer allocator.free(got);
        var want = std.ArrayList([]const u8).empty;
        defer want.deinit(allocator);
        try want.append(allocator, "Try first:");
        var step: usize = 0;
        while (step < state.steps) : (step += 1) {
            try want.append(allocator, try std.fmt.allocPrint(allocator, "{d}) {s}", .{ step + 1, STEPS[step] }));
        }
        // The first line is a literal, so it is not freed; the rest
        // are built here, so they are.
        defer for (want.items[1..]) |item| allocator.free(item);
        if (got.len != want.items.len) {
            try addFinding(findings_allocator, findings, "steps-one-per-line", try std.fmt.allocPrint(
                findings_allocator,
                "Try first has {d} lines, and {d} are expected",
                .{ got.len, want.items.len },
            ));
        } else {
            for (got, want.items) |actual, expected| {
                if (!std.mem.eql(u8, actual, expected)) {
                    try addFinding(findings_allocator, findings, "steps-one-per-line", try std.fmt.allocPrint(
                        findings_allocator,
                        "Try first reads \"{s}\", and \"{s}\" is expected",
                        .{ actual, expected },
                    ));
                    break;
                }
            }
        }
    }

    // The reasons are one per line, with the count of the rest.
    if (state.review == .reviewed and state.rounds == .notready) {
        const got = try linesOf(lines, "Why not ready to ship", allocator);
        defer allocator.free(got);
        const shown = @min(@max(state.reasons, 1), 3);
        var numbered: usize = 0;
        var more: usize = 0;
        var more_text: []const u8 = "";
        for (got) |line| {
            if (isNumbered(line)) numbered += 1;
            if (isMoreLine(line)) {
                more += 1;
                more_text = line;
            }
        }
        if (got.len == 0 or !std.mem.eql(u8, got[0], "Why not ready to ship:")) {
            try addFinding(findings_allocator, findings, "reasons-one-per-line", try allocator.dupe(
                u8,
                "the reasons do not start with the label",
            ));
        }
        if (numbered != shown) {
            try addFinding(findings_allocator, findings, "reasons-one-per-line", try std.fmt.allocPrint(
                findings_allocator,
                "{d} reasons are shown, and {d} should be",
                .{ numbered, shown },
            ));
        }
        if (state.reasons > 3) {
            const want_more = try std.fmt.allocPrint(findings_allocator, "and {d} more in the report", .{state.reasons - 3});
            defer findings_allocator.free(want_more);
            if (more != 1 or !std.mem.eql(u8, more_text, want_more)) {
                try addFinding(findings_allocator, findings, "reasons-one-per-line", try std.fmt.allocPrint(
                    findings_allocator,
                    "the line that says how many more are in the report is \"{s}\", and \"{s}\" is expected",
                    .{ more_text, want_more },
                ));
            }
        } else if (more != 0) {
            try addFinding(findings_allocator, findings, "reasons-one-per-line", try allocator.dupe(
                u8,
                "there is a line about more reasons, and there are no more",
            ));
        }
    }

    // The blocks come in order, with one blank line between them.
    try checkBlocks(findings_allocator, lines, findings);

    // Every fact is kept.
    try checkFacts(allocator, findings_allocator, state, text, findings);

    // The lines are clean.
    {
        for (lines) |line| {
            if (line.text.len > 0 and (line.text[line.text.len - 1] == ' ' or line.text[line.text.len - 1] == '\t')) {
                try addFinding(findings_allocator, findings, "clean-lines", try allocator.dupe(
                    u8,
                    "a line ends with a space",
                ));
                break;
            }
        }
        if (std.mem.indexOf(u8, text, "undefined") != null or
            std.mem.indexOf(u8, text, "NaN") != null or
            std.mem.indexOf(u8, text, "[object") != null)
        {
            try addFinding(findings_allocator, findings, "clean-lines", try allocator.dupe(
                u8,
                "the message holds undefined, NaN or [object",
            ));
        }
    }

    // A value with a line break in it adds no line.
    if (state.text == .multi) {
        var plain = state;
        plain.text = .plain;
        var plain_built = try buildRun(allocator, plain);
        defer plain_built.deinit(allocator);
        const plain_text = try message.chatSummary(allocator, plain_built.run);
        defer allocator.free(plain_text);
        if (!std.mem.eql(u8, text, plain_text)) {
            try addFinding(findings_allocator, findings, "a-line-break-in-a-value-adds-no-line", try allocator.dupe(
                u8,
                "a value with a line break in it changed the message",
            ));
        }
    }

    // The message fits in thirty lines.
    {
        var count = std.mem.count(u8, text, "\n") + 1;
        if (state.review == .reviewed and state.judge == .other) count += 1;
        if (count > 30) {
            try addFinding(findings_allocator, findings, "the-message-fits-in-thirty-lines", try std.fmt.allocPrint(
                findings_allocator,
                "the message is {d} lines with the judge line counted, and 30 is the most a run with every list full may print",
                .{count},
            ));
        }
    }

    // No control characters.
    {
        var bad = false;
        for (text) |c| {
            if (c <= 0x09 or (c >= 0x0b and c <= 0x1f) or (c >= 0x7f and c <= 0x9f)) {
                bad = true;
                break;
            }
        }
        if (bad) {
            try addFinding(findings_allocator, findings, "no-control-characters", try allocator.dupe(
                u8,
                "a control character reached the message",
            ));
        }
    }

    // The lists stop at three.
    {
        const next = try linesOf(lines, "Next likely asks", allocator);
        defer allocator.free(next);
        if (state.next_asks > 0 and next.len > 0) {
            const line = next[0];
            const has_more = std.mem.indexOf(u8, line, "; and ") != null;
            if ((state.next_asks > 3) != has_more) {
                try addFinding(findings_allocator, findings, "lists-stop-at-three", try std.fmt.allocPrint(
                    findings_allocator,
                    "{d} next asks, and the line reads \"{s}\"",
                    .{ state.next_asks, line },
                ));
            } else if (state.next_asks > 3) {
                const want = try std.fmt.allocPrint(findings_allocator, "; and {d} more in the report", .{state.next_asks - 3});
                defer findings_allocator.free(want);
                if (!std.mem.endsWith(u8, line, want)) {
                    try addFinding(findings_allocator, findings, "lists-stop-at-three", try std.fmt.allocPrint(
                        findings_allocator,
                        "the count of next asks left out is wrong: \"{s}\"",
                        .{line},
                    ));
                }
            }
        }
    }

    // The same run gives the same message.
    {
        const again = try message.chatSummary(allocator, built.run);
        defer allocator.free(again);
        if (!std.mem.eql(u8, text, again)) {
            try addFinding(findings_allocator, findings, "same-run-same-message", try allocator.dupe(
                u8,
                "two calls gave two messages",
            ));
        }
    }

    // A call for another run leaves nothing behind in this one.
    {
        var other = built;
        other.run.title = "Another run";
        other.run.path = "/tmp/another-run";
        other.run.moment = "Something else happens";
        other.run.try_first = &.{ "One", "Two" };
        other.run.url = "http://localhost:9999";
        const other_text = try message.chatSummary(allocator, other.run);
        defer allocator.free(other_text);
        if (other_text.len > 0) {
            const ok = std.mem.startsWith(u8, other_text, "Another run:") and
                std.mem.indexOf(u8, other_text, "/tmp/another-run/.100x/REPORT.html") != null and
                std.mem.indexOf(u8, other_text, "Something else happens") != null;
            if (!ok) {
                try addFinding(findings_allocator, findings, "no-memory-between-calls", try allocator.dupe(
                    u8,
                    "a call after an earlier run showed pieces of the earlier run",
                ));
            }
        }
    }
}

/// What the data says should be in the message.
const Wanted = struct {
    label: []const u8,
    count: usize,
};

/// The counts the data says, written from the data and not from the
/// code.
///
/// The list is written into the buffer the caller gives, because the
/// counts depend on the state and so cannot live in static memory.
fn wantedCounts(state: State, out: []Wanted) []Wanted {
    const reviewed = state.review == .reviewed;
    // The "Look first" line shows when something has to be looked at
    // first: no checks at all, both checks, a broken matrix, no
    // review, a judge that said no, or a judge that never said.
    const look_first: usize = if (state.checks == 0 or state.checks == 2 or
        state.matrix == .broken or !reviewed or state.rounds == .notready or
        state.rounds == .silent) 1 else 0;

    out[0] = .{ .label = "headline", .count = 1 };
    out[1] = .{ .label = "why", .count = 1 };
    out[2] = .{ .label = "Look first", .count = look_first };
    out[3] = .{ .label = "Why not ready to ship", .count = if (reviewed and state.rounds == .notready) 1 else 0 };
    out[4] = .{ .label = "The moment", .count = 1 };
    out[5] = .{ .label = "Run", .count = 1 };
    out[6] = .{ .label = "Open", .count = if (state.url == 1) 1 else 0 };
    out[7] = .{ .label = "Try first", .count = 1 };
    out[8] = .{ .label = "Must not break", .count = state.checks };
    out[9] = .{ .label = "Review", .count = 1 };
    out[10] = .{ .label = "Judged by", .count = if (reviewed and state.judge != .other) 1 else 0 };
    out[11] = .{ .label = "Judge rounds", .count = if (reviewed and state.rounds != .none) 1 else 0 };
    out[12] = .{ .label = "Looked at", .count = if (reviewed and state.rounds != .none) 1 else 0 };
    out[13] = .{ .label = "Screen sizes", .count = 1 };
    out[14] = .{ .label = "Asks", .count = if (state.asks == 1) 1 else 0 };
    out[15] = .{ .label = "Work", .count = if (state.work == 1) 1 else 0 };
    out[16] = .{ .label = "Report", .count = 1 };
    out[17] = .{ .label = "Next likely asks", .count = if (state.next_asks > 0) 1 else 0 };
    return out[0..18];
}

/// Checks that the blocks come in order, separated by one blank line.
fn checkBlocks(
    findings_allocator: std.mem.Allocator,
    lines: []const Line,
    findings: *std.ArrayList(Finding),
) !void {
    // A blank line leads, trails or doubles.
    if (lines.len == 0) return;
    if (lines[0].text.len == 0) {
        try addFinding(findings_allocator, findings, "blocks-in-order-with-one-blank-line-between", try findings_allocator.dupe(
            u8,
            "a blank line leads",
        ));
        return;
    }
    if (lines[lines.len - 1].text.len == 0) {
        try addFinding(findings_allocator, findings, "blocks-in-order-with-one-blank-line-between", try findings_allocator.dupe(
            u8,
            "a blank line trails",
        ));
        return;
    }
    for (lines, 0..) |line, index| {
        if (line.text.len == 0 and index + 1 < lines.len and lines[index + 1].text.len == 0) {
            try addFinding(findings_allocator, findings, "blocks-in-order-with-one-blank-line-between", try findings_allocator.dupe(
                u8,
                "a blank line doubles",
            ));
            return;
        }
    }

    // The labels come in the order they are written in.
    var last_rank: isize = -1;
    for (lines) |line| {
        const label = line.label orelse continue;
        var rank: isize = -1;
        for (ORDER, 0..) |candidate, index| {
            if (std.mem.eql(u8, candidate, label)) {
                rank = @intCast(index);
                break;
            }
        }
        if (rank < 0) continue;
        if (rank < last_rank) {
            try addFinding(findings_allocator, findings, "blocks-in-order-with-one-blank-line-between", try std.fmt.allocPrint(
                findings_allocator,
                "the parts come in the wrong order at \"{s}\"",
                .{line.text},
            ));
            return;
        }
        last_rank = rank;
    }

    // The blocks that must start on their own.
    try requireBlockStart(findings_allocator, lines, "The moment", findings);
    try requireBlockStart(findings_allocator, lines, "Report", findings);

    const blank_count = blk: {
        var count: usize = 0;
        for (lines) |line| {
            if (line.text.len == 0) count += 1;
        }
        break :blk count;
    };
    if (blank_count != 3) {
        try addFinding(findings_allocator, findings, "blocks-in-order-with-one-blank-line-between", try std.fmt.allocPrint(
            findings_allocator,
            "there are {d} blank lines, and 3 are expected between 4 blocks",
            .{blank_count},
        ));
    }
}

/// Checks that a label starts its own block.
fn requireBlockStart(
    findings_allocator: std.mem.Allocator,
    lines: []const Line,
    wanted: []const u8,
    findings: *std.ArrayList(Finding),
) !void {
    for (lines, 0..) |line, index| {
        if (line.label) |label| {
            if (!std.mem.eql(u8, label, wanted)) continue;
            if (index == 0) return;
            if (lines[index - 1].text.len != 0) {
                try addFinding(findings_allocator, findings, "blocks-in-order-with-one-blank-line-between", try std.fmt.allocPrint(
                    findings_allocator,
                    "{s} does not start its own block",
                    .{wanted},
                ));
            }
            return;
        }
    }
}

/// Checks that every fact the data holds is in the message.
fn checkFacts(
    allocator: std.mem.Allocator,
    findings_allocator: std.mem.Allocator,
    state: State,
    text: []const u8,
    findings: *std.ArrayList(Finding),
) !void {
    var missing = std.ArrayList([]const u8).empty;
    defer missing.deinit(allocator);

    // Every entry in the list is owned by the allocator, so the list
    // can be freed in one sweep at the end.
    try missing.append(allocator, try allocator.dupe(u8, "Run: npm start"));
    if (state.url == 1) try missing.append(allocator, try allocator.dupe(u8, "Open: http://localhost:5173"));
    try missing.append(allocator, try std.fmt.allocPrint(allocator, "The moment: {s}", .{MOMENT[0 .. MOMENT.len - 1]}));
    try missing.append(allocator, try std.fmt.allocPrint(allocator, "Report: file://{s}/.100x/REPORT.html", .{PATH}));
    try missing.append(allocator, try allocator.dupe(u8, "Review"));

    for (CHECKS[0..state.checks]) |item| {
        try missing.append(allocator, try allocator.dupe(u8, item.summary));
    }

    if (state.review == .reviewed and state.rounds != .none) {
        try missing.append(allocator, try allocator.dupe(u8, "Judge rounds: 2 of 3 done"));
        try missing.append(allocator, try allocator.dupe(u8, "Looked at: the code and how it behaves"));
        try missing.append(allocator, try allocator.dupe(u8, lastWord(state.rounds)));
    }

    if (state.review == .reviewed and state.judge != .other) {
        try missing.append(allocator, try allocator.dupe(u8, if (state.judge == .solo)
            "Judged by: the same model that built it. A solo run, so no other model looked"
        else
            "Judged by: the same model that built it"));
    }

    if (state.asks == 1) try missing.append(allocator, try allocator.dupe(u8, "Asks: 2 of 3 closed"));
    if (state.work == 1) try missing.append(allocator, try allocator.dupe(u8, "Work: 2 h of 3 h asked for, 4 rounds"));

    switch (state.matrix) {
        .skipped => try missing.append(allocator, try allocator.dupe(u8, "Screen sizes: skipped, a command line tool has no screen")),
        .ok => try missing.append(allocator, try allocator.dupe(u8, "Screen sizes: 0 broken, 1 weak, 15 sizes and 148 elements checked")),
        .none => try missing.append(allocator, try allocator.dupe(u8, "Screen sizes: not run")),
        .broken => try missing.append(allocator, try allocator.dupe(u8, "Screen sizes: 4 broken, 1 weak, 15 sizes and 148 elements checked")),
    }

    if (state.next_asks > 0) {
        const shown = @min(state.next_asks, 3);
        var line = std.ArrayList(u8).empty;
        defer line.deinit(allocator);
        try line.appendSlice(allocator, "Next likely asks: ");
        var index: usize = 0;
        while (index < shown) : (index += 1) {
            if (index > 0) try line.appendSlice(allocator, "; ");
            try line.appendSlice(allocator, NEXT[index]);
        }
        if (state.next_asks > 3) {
            try line.print(allocator, "; and {d} more in the report", .{state.next_asks - 3});
        }
        try missing.append(allocator, try line.toOwnedSlice(allocator));
    }

    if (state.review == .reviewed and state.rounds == .notready) {
        const shown = @min(state.reasons, 3);
        for (REASONS[0..shown]) |reason| {
            try missing.append(allocator, try allocator.dupe(u8, reason.title));
        }
    }

    defer for (missing.items) |item| allocator.free(item);

    for (missing.items) |item| {
        if (std.mem.indexOf(u8, text, item) == null) {
            try addFinding(findings_allocator, findings, "every-fact-is-kept", try std.fmt.allocPrint(
                findings_allocator,
                "the message lost \"{s}\"",
                .{item},
            ));
        }
    }
}

/// Checks that a change shows in the message, and changes nothing
/// else.
fn checkTransition(
    allocator: std.mem.Allocator,
    findings_allocator: std.mem.Allocator,
    before: State,
    after: State,
    field: Field,
    value: usize,
    findings: *std.ArrayList(Finding),
) !void {
    var before_built = try buildRun(allocator, before);
    defer before_built.deinit(allocator);
    var after_built = try buildRun(allocator, after);
    defer after_built.deinit(allocator);

    const before_text = try message.chatSummary(allocator, before_built.run);
    defer allocator.free(before_text);
    const after_text = try message.chatSummary(allocator, after_built.run);
    defer allocator.free(after_text);

    // The value the field was changed to, for the message.
    const value_text = try fieldValue(allocator, field, value);
    defer allocator.free(value_text);

    // A change in the text or a blank step shows in the message too,
    // so the check that the message changed is skipped for those two.
    const shows = switch (field) {
        .text, .blank => false,
        else => true,
    };
    if (shows and std.mem.eql(u8, before_text, after_text)) {
        try addFinding(findings_allocator, findings, "a-change-shows-in-the-message", try std.fmt.allocPrint(
            findings_allocator,
            "changing {s} to {s} changed nothing in the message",
            .{ fieldName(field), value_text },
        ));
        return;
    }

    // Every part of the message that is not about the changed piece
    // reads exactly as it did.
    const before_lines = try parse(before_text, allocator);
    defer allocator.free(before_lines);
    const after_lines = try parse(after_text, allocator);
    defer allocator.free(after_lines);

    const families = familiesOf(field);
    for (ORDER) |label| {
        var owned = false;
        for (families) |family| {
            if (std.mem.eql(u8, family, label)) owned = true;
        }
        if (owned) continue;

        const was = try joined(allocator, before_lines, label);
        defer allocator.free(was);
        const now = try joined(allocator, after_lines, label);
        defer allocator.free(now);
        if (!std.mem.eql(u8, was, now)) {
            try addFinding(findings_allocator, findings, "a-change-changes-nothing-else", try std.fmt.allocPrint(
                findings_allocator,
                "changing {s} to {s} also changed what {s} says: \"{s}\" became \"{s}\"",
                .{ fieldName(field), value_text, label, was, now },
            ));
            return;
        }
    }
}

/// The lines a label owns, joined with newlines.
fn joined(allocator: std.mem.Allocator, lines: []const Line, label: []const u8) ![]const u8 {
    var out = std.ArrayList(u8).empty;
    var first = true;
    for (lines) |line| {
        if (line.label) |owner| {
            if (!std.mem.eql(u8, owner, label)) continue;
        } else continue;
        if (!first) try out.appendSlice(allocator, "\n");
        try out.appendSlice(allocator, line.text);
        first = false;
    }
    return try out.toOwnedSlice(allocator);
}

/// How many findings of one kind are kept.
///
/// The same invariant usually fails in the same way in every state it
/// fails in, so a handful of them is enough to see the fault. The
/// count of states it failed in is kept, so nothing is lost.
pub const MAX_PER_KIND: usize = 3;

/// Adds a finding, with the name and the detail.
///
/// The findings of one kind are capped, so a fault that shows up in
/// every state does not fill the memory. The count of states it
/// showed up in is kept alongside.
fn addFinding(
    allocator: std.mem.Allocator,
    findings: *std.ArrayList(Finding),
    name: []const u8,
    detail: []const u8,
) !void {
    var same_kind: usize = 0;
    for (findings.items) |finding| {
        if (std.mem.eql(u8, finding.name, name)) same_kind += 1;
    }
    if (same_kind >= MAX_PER_KIND) {
        // The detail of the ones past the cap is not kept, so nothing
        // is allocated for them.
        for (findings.items) |*finding| {
            if (std.mem.eql(u8, finding.name, name)) {
                finding.count += 1;
                break;
            }
        }
        return;
    }
    // The detail is copied into the findings' allocator, so it lives
    // as long as the finding does and not as long as the state it was
    // found in.
    const kept = try allocator.dupe(u8, detail);
    errdefer allocator.free(kept);
    try findings.append(allocator, .{ .name = name, .detail = kept, .count = 1 });
}

/// Frees a report's findings.
pub fn freeReport(allocator: std.mem.Allocator, report: Report) void {
    for (report.findings) |finding| allocator.free(finding.detail);
    allocator.free(report.findings);
    if (report.held.len > 0) allocator.free(report.held);
    if (report.reached.len > 0) allocator.free(report.reached);
}

test "the checker finds no findings" {
    const allocator = std.testing.allocator;
    const report = try runCheck(allocator);
    defer freeReport(allocator, report);
    for (report.findings) |finding| {
        std.debug.print("FAIL  {s}: {s}\n", .{ finding.name, finding.detail });
    }
    try std.testing.expectEqual(@as(usize, 0), report.findings.len);
}

test "the checker explores the same states as upstream" {
    const allocator = std.testing.allocator;
    const report = try runCheck(allocator);
    defer freeReport(allocator, report);

    // Upstream's own checker reaches 9223 states and 149780
    // transitions over this model, with a deepest path of 9. The port
    // must reach the same set, or the two are not checking the same
    // thing.
    try std.testing.expectEqual(@as(usize, 9223), report.states);
    try std.testing.expectEqual(@as(usize, 149780), report.transitions);
    try std.testing.expectEqual(@as(usize, 9), report.deepest);
    try std.testing.expect(report.exhaustive);

    // Every invariant held.
    for (report.held, INVARIANTS) |ok, name| {
        try std.testing.expect(ok);
        _ = name;
    }
}
