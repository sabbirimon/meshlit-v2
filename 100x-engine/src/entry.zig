//! The run entry: the JSON shape a run carries, and the two ways the
//! engine reads it.
//!
//! Upstream's `run.json` is written by `100x run set`, so the field
//! names are the upstream ones. The engine reads the entry twice: the
//! message builder wants the run as the report sees it, and the
//! verifier wants the run file's own state plus what the world
//! around it held. The two readings are separate because upstream's
//! are separate: `lib/report.mjs` reads one shape and
//! `lib/finish.mjs` reads another.
//!
//! The entry lives here rather than in the command-line driver so
//! that every caller — the differential parity harness, the desktop
//! host's native binding — reads a run the same way. One parser, one
//! set of rules, one place a mismatch can hide.

const std = @import("std");
const model = @import("model.zig");
const run_mod = @import("run.zig");
const verify = @import("verify.zig");
const ledger_mod = @import("ledger.zig");

/// The JSON shape of a run entry.
///
/// Anything the verifier needs that is not in the entry arrives in a
/// `_context` object, which the harness builds to match the on-disk
/// state.
pub const Entry = struct {
    /// The run mode.
    mode: ?[]const u8 = null,
    /// The project title.
    title: ?[]const u8 = null,
    /// The one-sentence pitch.
    pitch: ?[]const u8 = null,
    /// The verdict.
    verdict: ?[]const u8 = null,
    /// Why the verdict.
    verdictWhy: ?[]const u8 = null,
    /// The moment.
    moment: ?[]const u8 = null,
    /// The project's own start command.
    runCmd: ?[]const u8 = null,
    /// The address it opens at.
    url: ?[]const u8 = null,
    /// The try-first steps.
    tryFirst: ?[]const []const u8 = null,
    /// The review status.
    reviewStatus: ?[]const u8 = null,
    /// The model that judged.
    reviewModel: ?[]const u8 = null,
    /// The note on an unreviewed run.
    reviewNote: ?[]const u8 = null,
    /// The hero image, relative to the run folder.
    hero: ?[]const u8 = null,
    /// The must-not-break checks.
    mustNotBreak: ?[]const CheckJson = null,
    /// The review, as the message sees it.
    review: ?ReviewJson = null,
    /// The screen-size matrix.
    matrix: ?MatrixJson = null,
    /// Why the matrix was skipped.
    matrixSkipped: ?[]const u8 = null,
    /// The asks.
    asks: ?AsksJson = null,
    /// The work.
    work: ?WorkJson = null,
    /// The next likely asks.
    nextAsks: ?[]const []const u8 = null,
    /// The run folder.
    path: ?[]const u8 = null,
    /// The verifier's outside-world state.
    context: ?ContextJson = null,
};

pub const CheckJson = struct {
    kind: []const u8 = "",
    status: []const u8 = "",
    summary: []const u8 = "",
    sentence: []const u8 = "",
    hasOutput: bool = false,
};

pub const ReasonJson = struct {
    title: []const u8 = "",
    after: []const u8 = "",
    state: []const u8 = "",
};

pub const RoundsJson = struct {
    held: u32 = 0,
    planned: u32 = 0,
    lenses: ?[]const []const u8 = null,
    usual: ?u32 = null,
    lastReady: ?bool = null,
    why: ?[]const ReasonJson = null,
};

pub const ReviewJson = struct {
    status: []const u8 = "unreviewed",
    model: []const u8 = "",
    note: []const u8 = "",
    flags: u32 = 0,
    fixed: u32 = 0,
    rejected: u32 = 0,
    deferred: u32 = 0,
    sameAsBuilder: bool = false,
    solo: bool = false,
    rounds: ?RoundsJson = null,
};

pub const MatrixJson = struct {
    viewports: u32 = 0,
    examined: u32 = 0,
    totals: ?TotalsJson = null,
};

pub const TotalsJson = struct {
    broken: u32 = 0,
    weak: u32 = 0,
};

pub const AsksJson = struct {
    total: u32 = 0,
    closed: u32 = 0,
};

pub const WorkJson = struct {
    minutes: u32 = 0,
    totalMinutes: u32 = 0,
    rounds: u32 = 0,
    stoppedEarly: ?[]const u8 = null,
};

pub const AskJson = struct {
    text: []const u8 = "",
    status: []const u8 = "open",
};

pub const ClaimJson = struct {
    property: []const u8 = "",
    coveredCommit: []const u8 = "",
    lastRunMs: i64 = 0,
    lastPassed: bool = false,
    evidence: ?[]const EvidenceJson = null,
};

pub const EvidenceJson = struct {
    kind: []const u8 = "file",
    pointer: []const u8 = "",
};

pub const ContextJson = struct {
    polishPasses: ?[]const []const u8 = null,
    judgeLoops: ?[]const []const u8 = null,
    reviewRows: usize = 0,
    roundRows: usize = 0,
    asks: ?[]const AskJson = null,
    asksFound: bool = false,
    claims: ?[]const ClaimJson = null,
    heroIsRealPng: bool = false,
    matrixIsFresh: bool = false,
    matrixExists: bool = false,
    usualPasses: u32 = 3,
    dudPasses: u32 = 2,
    clockUsedPercent: ?u8 = null,
    clockRunning: bool = false,
    verifyEnabled: bool = true,
};

/// The lists the verifier's context points at.
///
/// The context holds slices into these, so they must outlive the
/// context. The caller frees them when the run is done.
pub const ContextLists = struct {
    /// The asks from the project ledger.
    asks: std.ArrayList(ledger_mod.Ask) = .empty,
    /// The claims from the ledger.
    claims: std.ArrayList(ledger_mod.Claim) = .empty,
    /// The evidence for each claim.
    evidence: std.ArrayList(ledger_mod.Evidence) = .empty,
    /// The must-not-break checks the verifier reads.
    checks: std.ArrayList(verify.CheckOutcome) = .empty,
    /// The must-not-break checks the message reads.
    message_checks: std.ArrayList(model.Check) = .empty,

    /// Frees every list.
    pub fn deinit(self: *ContextLists, allocator: std.mem.Allocator) void {
        self.asks.deinit(allocator);
        self.claims.deinit(allocator);
        self.evidence.deinit(allocator);
        self.checks.deinit(allocator);
        self.message_checks.deinit(allocator);
    }
};

/// Turns the JSON entry into the run state the verifier reads.
pub fn toRunState(entry: Entry) run_mod.RunState {
    var state = run_mod.RunState{
        .title = entry.title orelse "",
        .pitch = entry.pitch orelse "",
        .verdict = entry.verdict orelse "",
        .verdict_why = entry.verdictWhy orelse "",
        .moment = entry.moment orelse "",
        .run_cmd = entry.runCmd orelse "",
        .url = entry.url,
        .review_status = entry.reviewStatus orelse "unreviewed",
        .review_model = entry.reviewModel orelse "",
        .review_note = entry.reviewNote orelse "",
        .hero = entry.hero,
    };
    if (entry.mode) |mode| {
        state.mode = parseMode(mode) orelse .normal;
    }
    if (entry.tryFirst) |steps| {
        state.try_first = steps;
    }
    return state;
}

/// The mode names as the run file writes them.
pub fn parseMode(name: []const u8) ?run_mod.Mode {
    const modes = [_]run_mod.Mode{ .normal, .mockup, .wrapup, .overnight, .solo, .continue_run };
    for (modes) |mode| {
        if (std.mem.eql(u8, mode.name(), name)) return mode;
    }
    return null;
}

/// Turns the JSON entry into the run the message builder reads.
///
/// The lists the run points at live in `lists`, which outlives the
/// run. The caller frees them.
pub fn toRun(allocator: std.mem.Allocator, entry: Entry, lists: *ContextLists) model.Run {
    var run = model.Run{
        .title = entry.title orelse "",
        .verdict_text = entry.verdict orelse "",
        .verdict_why = entry.verdictWhy orelse "",
        .moment = entry.moment orelse "",
        .run_cmd = entry.runCmd orelse "",
        .url = entry.url,
        .try_first = entry.tryFirst orelse &.{},
        .next_asks = entry.nextAsks orelse &.{},
        .path = entry.path orelse "",
    };
    // The message reads the review object, which holds the status, the
    // model and the rest. The entry's own reviewStatus and
    // reviewModel are what the verifier reads from the run file, and
    // they are the same words, so they seed the object.
    run.review = .{
        .status = entry.reviewStatus orelse "unreviewed",
        .model = entry.reviewModel orelse "",
        .note = entry.reviewNote orelse "",
    };
    run.verdict = parseVerdict(entry.verdict orelse "");
    if (entry.mode) |mode| run.mode = mode;
    if (entry.mustNotBreak) |checks| {
        for (checks) |check| {
            lists.message_checks.append(allocator, .{
                .kind = check.kind,
                .status = check.status,
                .summary = check.summary,
                .sentence = check.sentence,
            }) catch continue;
        }
        run.must_not_break = lists.message_checks.items;
    }
    if (entry.review) |review| {
        run.review = .{
            .status = review.status,
            .model = review.model,
            .note = review.note,
            .flags = review.flags,
            .fixed = review.fixed,
            .rejected = review.rejected,
            .deferred = review.deferred,
            .same_as_builder = review.sameAsBuilder,
            .solo = review.solo,
        };
        if (review.rounds) |rounds| {
            const lenses: []const []const u8 = rounds.lenses orelse &.{};
            run.review.rounds = .{
                .held = rounds.held,
                .planned = rounds.planned,
                .lenses = lenses,
                .usual = rounds.usual,
                .last_ready = rounds.lastReady,
                .why = reasonsOf(rounds.why),
            };
        }
    }
    if (entry.matrix) |matrix| {
        run.matrix = .{
            .viewports = matrix.viewports,
            .examined = matrix.examined,
            .totals = if (matrix.totals) |totals|
                .{ .broken = totals.broken, .weak = totals.weak }
            else
                .{},
        };
    }
    run.matrix_skipped = entry.matrixSkipped;
    if (entry.asks) |asks| {
        run.asks = .{ .total = asks.total, .closed = asks.closed };
    }
    if (entry.work) |work| {
        run.work = .{
            .minutes = work.minutes,
            .total_minutes = work.totalMinutes,
            .rounds = work.rounds,
            .stopped_early = work.stoppedEarly,
        };
    }
    return run;
}

fn reasonsOf(why: ?[]const ReasonJson) []const model.Reason {
    const items = why orelse return &.{};
    if (items.len == 0) return &.{};
    var out = std.heap.page_allocator.alloc(model.Reason, items.len) catch return &.{};
    for (items, 0..) |reason, index| {
        out[index] = .{
            .title = reason.title,
            .after = reason.after,
            .state = reason.state,
        };
    }
    return out;
}

/// The verdict names upstream writes.
pub fn parseVerdict(name: []const u8) model.Verdict {
    if (std.mem.eql(u8, name, "ship")) return .ship;
    if (std.mem.eql(u8, name, "dud")) return .dud;
    return .other;
}

/// Turns the JSON context into the verifier's context.
///
/// The lists the context points at live in `lists`, which outlives the
/// context. The caller frees them.
pub fn toVerifyContext(allocator: std.mem.Allocator, entry: Entry, lists: *ContextLists) !verify.VerifyContext {
    const json = entry.context orelse return verify.VerifyContext{};
    var context = verify.VerifyContext{
        .review_rows = json.reviewRows,
        .round_rows = json.roundRows,
        .asks_found = json.asksFound,
        .hero_is_real_png = json.heroIsRealPng,
        .matrix_is_fresh = json.matrixIsFresh,
        .matrix_exists = json.matrixExists,
        .usual_passes = json.usualPasses,
        .dud_passes = json.dudPasses,
        .clock_used_percent = json.clockUsedPercent,
        .clock_running = json.clockRunning,
        .verify_enabled = json.verifyEnabled,
    };
    if (json.polishPasses) |passes| context.polish_passes = passes;
    if (json.judgeLoops) |loops| context.judge_loops = loops;

    if (json.asks) |asks| {
        for (asks) |ask| {
            lists.asks.append(allocator, .{ .text = ask.text, .status = ask.status }) catch continue;
        }
        context.asks = lists.asks.items;
    }
    if (json.claims) |claims| {
        for (claims) |claim| {
            const start = lists.evidence.items.len;
            if (claim.evidence) |items| {
                for (items) |item| {
                    lists.evidence.append(allocator, .{
                        .kind = parseEvidenceKind(item.kind),
                        .pointer = item.pointer,
                    }) catch continue;
                }
            }
            lists.claims.append(allocator, .{
                .property = claim.property,
                .covered_commit = claim.coveredCommit,
                .last_run_ms = claim.lastRunMs,
                .last_passed = claim.lastPassed,
                .evidence = lists.evidence.items[start..],
            }) catch continue;
        }
        context.claims = lists.claims.items;
    }
    if (entry.mustNotBreak) |checks| {
        for (checks) |check| {
            lists.checks.append(allocator, .{
                .kind = check.kind,
                .status = check.status,
                .summary = check.summary,
                .sentence = check.sentence,
                .has_output = check.hasOutput,
            }) catch continue;
        }
        context.checks = lists.checks.items;
    }
    return context;
}

/// The evidence kinds upstream writes.
pub fn parseEvidenceKind(name: []const u8) ledger_mod.EvidenceKind {
    if (std.mem.eql(u8, name, "command")) return .command;
    if (std.mem.eql(u8, name, "number")) return .number;
    if (std.mem.eql(u8, name, "commit")) return .commit;
    if (std.mem.eql(u8, name, "text")) return .text;
    return .file;
}

test "an empty entry reads as an empty run" {
    const allocator = std.testing.allocator;
    var lists = ContextLists{};
    defer lists.deinit(allocator);
    const entry = Entry{};
    const run = toRun(allocator, entry, &lists);
    try std.testing.expectEqualStrings("", run.title);
    try std.testing.expectEqual(model.Verdict.other, run.verdict);
    try std.testing.expectEqualStrings("unreviewed", run.review.status);
}

test "a verdict name picks the verdict" {
    try std.testing.expectEqual(model.Verdict.ship, parseVerdict("ship"));
    try std.testing.expectEqual(model.Verdict.dud, parseVerdict("dud"));
    try std.testing.expectEqual(model.Verdict.other, parseVerdict("maybe"));
}

test "a mode name picks the mode" {
    try std.testing.expectEqual(run_mod.Mode.mockup, parseMode("mockup").?);
    try std.testing.expectEqual(run_mod.Mode.continue_run, parseMode("continue").?);
    try std.testing.expect(parseMode("nonsense") == null);
}
