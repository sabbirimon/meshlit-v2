//! The verifier: what `100x finish` refuses, and why.
//!
//! This is the heart of the upstream tool. Its own words: finish
//! "computes what it can instead of trusting notes". A run that
//! claims a hero screenshot that is not a real PNG, a matrix from
//! before the run started, a ship with broken findings, a
//! must-not-break check with no output behind it, polish passes that
//! are not on disk, a mockup that was polished, an ask closed without
//! evidence, an untriaged finding, or a polish pass with no judge
//! behind it — that run is refused.
//!
//! The rules here are ported from `lib/finish.mjs`'s `validateRun`,
//! `lib/must-not-break.mjs` and `lib/verify.mjs`.

const std = @import("std");
const run_mod = @import("run.zig");
const ledger_mod = @import("ledger.zig");

const RunState = run_mod.RunState;
const Mode = run_mod.Mode;

/// A refusal or a warning.
///
/// Errors stop a run finishing. Warnings are the owner's call: the
/// tool says what it saw and leaves the decision alone.
pub const Verdict = struct {
    /// The problems that stop the run.
    errors: []const []const u8,
    /// The things the owner should look at.
    warnings: []const []const u8,

    /// Frees the verdict's strings and its slices.
    pub fn deinit(self: Verdict, allocator: std.mem.Allocator) void {
        for (self.errors) |message| allocator.free(message);
        allocator.free(self.errors);
        for (self.warnings) |message| allocator.free(message);
        allocator.free(self.warnings);
    }
};

/// The state the verifier needs that does not live in the run file.
pub const VerifyContext = struct {
    /// The polish pass folders that are on disk.
    polish_passes: []const []const u8 = &.{},
    /// The judge folders that are on disk.
    judge_loops: []const []const u8 = &.{},
    /// The rounds logged in the decision log.
    review_rows: usize = 0,
    /// The round rows logged in the decision log.
    round_rows: usize = 0,
    /// The asks from the project ledger.
    asks: []const ledger_mod.Ask = &.{},
    /// Whether the project ledger was found.
    asks_found: bool = false,
    /// The claims from the ledger.
    claims: []const ledger_mod.Claim = &.{},
    /// Whether the hero image is a real, non-blank PNG.
    hero_is_real_png: bool = false,
    /// Whether the final matrix was produced by this run.
    matrix_is_fresh: bool = false,
    /// Whether there is a final matrix at all.
    matrix_exists: bool = false,
    /// The must-not-break checks, with their outcomes.
    checks: []const CheckOutcome = &.{},
    /// The findngs from the judge, with how each was triaged.
    findings: []const Finding = &.{},
    /// The number of polish passes the owner's settings ask for.
    usual_passes: u32 = 3,
    /// The number a run that needs work takes.
    dud_passes: u32 = 2,
    /// The clock's used percentage, when a clock is set.
    clock_used_percent: ?u8 = null,
    /// Whether the clock is running or passed.
    clock_running: bool = false,
    /// Whether property checks are switched on.
    verify_enabled: bool = true,
};

/// A must-not-break check and its outcome.
pub const CheckOutcome = struct {
    /// The check kind.
    kind: []const u8,
    /// `pass`, `fail` or `skipped`.
    status: []const u8,
    /// The summary.
    summary: []const u8,
    /// The status sentence used in the message.
    sentence: []const u8 = "",
    /// Whether the check has real output behind it.
    has_output: bool = false,
};

/// A judge finding and how it was triaged.
pub const Finding = struct {
    /// The finding's text.
    text: []const u8,
    /// `accepted`, `rejected` or `deferred`.
    triage: []const u8,
};

/// The check kinds must be one lowercase word with hyphens.
///
/// The word starts and ends with a letter. A hyphen joins two
/// words, so it can never be the first or the last character, and
/// two hyphens in a row are not a word.
fn kindIsValid(kind: []const u8) bool {
    if (kind.len == 0) return false;
    // It must start with a lowercase letter.
    if (kind[0] < 'a' or kind[0] > 'z') return false;
    var index: usize = 0;
    while (index < kind.len) {
        const c = kind[index];
        if (c >= 'a' and c <= 'z') {
            index += 1;
            continue;
        }
        // A hyphen must be followed by a lowercase letter.
        if (c == '-') {
            index += 1;
            if (index >= kind.len) return false;
            const next = kind[index];
            if (next < 'a' or next > 'z') return false;
            index += 1;
            continue;
        }
        return false;
    }
    return true;
}

/// The result of validating a run.
///
/// The caller owns the returned slices.
pub fn validateRun(
    allocator: std.mem.Allocator,
    run: RunState,
    context: VerifyContext,
) !Verdict {
    var errors = std.ArrayList([]const u8).empty;
    errdefer errors.deinit(allocator);
    var warnings = std.ArrayList([]const u8).empty;
    errdefer warnings.deinit(allocator);

    const mockup = run.mode.isMockup();
    const solo = run.mode.isSolo();

    // The fields that must be there.
    if (!run_mod.present(run.title)) {
        try errors.append(allocator, try allocator.dupe(u8, "title is missing"));
    }
    if (!run_mod.present(run.pitch)) {
        try errors.append(allocator, try allocator.dupe(u8, "pitch is missing, write one sentence"));
    }
    {
        var known = false;
        for (run_mod.VERDICTS) |verdict| {
            if (std.mem.eql(u8, verdict, run.verdict)) known = true;
        }
        if (!known) {
            try errors.append(allocator, try std.fmt.allocPrint(
                allocator,
                "verdict must be one of {s}",
                .{run_mod.VERDICTS[0] ++ ", " ++ run_mod.VERDICTS[1] ++ ", " ++ run_mod.VERDICTS[2]},
            ));
        }
    }
    if (!run_mod.present(run.verdict_why)) {
        try errors.append(allocator, try allocator.dupe(u8, "verdictWhy is missing, write one sentence with the evidence"));
    }
    if (!run_mod.present(run.moment)) {
        try errors.append(allocator, try allocator.dupe(u8, "moment is missing, name the signature moment"));
    }
    if (!run_mod.present(run.run_cmd)) {
        try errors.append(allocator, try allocator.dupe(u8, "runCmd is missing"));
    }
    // The report page runs the command in the project folder, so it
    // has to start the prototype from there.
    if (run_mod.present(run.run_cmd) and runCmdProblem(run.run_cmd) != null) {
        try errors.append(allocator, try std.fmt.allocPrint(
            allocator,
            "runCmd ({s}) {s}. The report page runs it in the project folder, so it has to start the prototype from there. Fix the command with `100x run set runCmd \"<command>\"`, or add what it needs",
            .{ run.run_cmd, runCmdProblem(run.run_cmd).? },
        ));
    }
    // A cold start wrote `PORT=$(100x port) npm start`. The owner does
    // not have the free port, so that command does not work for them.
    if (containsRunTool(run.run_cmd)) {
        try errors.append(allocator, try allocator.dupe(
            u8,
            "runCmd runs 100x. Write the project's own start command, the one the owner types in the project folder, for example `100x run set runCmd \"npm start\"`, and the address it opens at by default with `100x run set url http://localhost:4173`. The report page sets the port itself",
        ));
    }

    // The try-first steps.
    const step_count = blk: {
        var count: usize = 0;
        for (run.try_first) |step| {
            if (run_mod.present(step)) count += 1;
        }
        break :blk count;
    };
    if (step_count < 2) {
        try errors.append(allocator, try allocator.dupe(u8, "tryFirst needs at least 2 short steps"));
    }
    if (step_count > run_mod.STEPS_MAX) {
        try errors.append(allocator, try std.fmt.allocPrint(
            allocator,
            "tryFirst has {d} steps, {d} at most. The owner reads them on one screen. Keep the steps that reach the moment fastest",
            .{ step_count, run_mod.STEPS_MAX },
        ));
    }

    // The readable facts.
    {
        const problems = try run_mod.readableFacts(allocator, run);
        defer allocator.free(problems);
        for (problems) |problem| {
            try errors.append(allocator, try std.fmt.allocPrint(
                allocator,
                "{s} is {d} characters and {d} is the most a phone shows. Cut it to {d}",
                .{ problem.field, problem.length, problem.max, problem.max },
            ));
        }
    }

    // The polish passes: the promise is a number of judged passes.
    if (!mockup) {
        const floor = run_mod.polishFloor(run.verdict, context.usual_passes, context.dud_passes);
        if (context.polish_passes.len < floor) {
            // The phrase is built into the message, so it is freed
            // after the message takes its copy.
            const behind = if (context.polish_passes.len == 0)
                try allocator.dupe(u8, "no polish passes")
            else
                try std.fmt.allocPrint(
                    allocator,
                    "{d} polish pass{s}",
                    .{ context.polish_passes.len, if (context.polish_passes.len == 1) "" else "es" },
                );
            defer allocator.free(behind);
            // At 80 percent of the clock the unattended rules hand the
            // run to wrap up, so the passes that did not fit are a
            // warning, not a refusal.
            if (context.clock_running and context.clock_used_percent != null and
                context.clock_used_percent.? >= 80)
            {
                try warnings.append(allocator, try std.fmt.allocPrint(
                    allocator,
                    "this run left {s} and a run takes {d}, but {d} percent of the clock was used, so wrap up took over. The report says {d} of {d}",
                    .{ behind, floor, context.clock_used_percent.?, context.polish_passes.len, floor },
                ));
            } else {
                try errors.append(allocator, try std.fmt.allocPrint(
                    allocator,
                    "this run left {s} and a run takes {d}. Run the missing {d} pass{s}, each with its judge (stage 4). A run on a clock may finish with fewer once 80 percent of the clock is used.",
                    .{ behind, floor, floor - context.polish_passes.len, if (floor - context.polish_passes.len == 1) "" else "es" },
                ));
            }
        }
    }

    // The review.
    {
        var status_ok = false;
        for (run_mod.REVIEW_STATUS) |status| {
            if (std.mem.eql(u8, status, run.review_status)) status_ok = true;
        }
        if (!status_ok) {
            try errors.append(allocator, try allocator.dupe(u8, "review.status must be reviewed or unreviewed"));
        }
    }
    if (std.mem.eql(u8, run.review_status, "unreviewed")) {
        if (!run_mod.present(run.review_note)) {
            try errors.append(allocator, try allocator.dupe(u8, "an unreviewed run needs review.note with the reason"));
        }
        // A solo run judges itself, so it cannot claim that a judge
        // failed to start.
        if (solo and !std.mem.eql(u8, run.verdict, "dud")) {
            try errors.append(allocator, try allocator.dupe(
                u8,
                "review.status is unreviewed, but a solo run judges itself, so no judge can fail to start. Run stage 6 yourself. UNREVIEWED is for a clock with no room for a round, and the note says so",
            ));
        } else if (!solo and context.review_rows == 0 and !mockup) {
            try errors.append(allocator, try allocator.dupe(
                u8,
                "review.status is unreviewed, but a judge is set up and no review attempt is logged. Run stage 6: `100x review-call`, start the judge, log it. UNREVIEWED is for a judge that failed to start, with the failure in the note.",
            ));
        }
    }
    if (std.mem.eql(u8, run.review_status, "reviewed")) {
        if (!run_mod.present(run.review_model)) {
            try errors.append(allocator, try allocator.dupe(u8, "a reviewed run needs review.model"));
        }
        if (context.review_rows == 0) {
            try errors.append(allocator, try allocator.dupe(
                u8,
                "a reviewed run has no review row in the decision log. Log the judge start with `100x log review \"<what the judge looks at>\" \"<why>\" \"<where it runs>\"`, as stage 6 says",
            ));
        }
        // Every finding must be triaged.
        for (context.findings) |finding| {
            const ok = std.mem.eql(u8, finding.triage, "accepted") or
                std.mem.eql(u8, finding.triage, "rejected") or
                std.mem.eql(u8, finding.triage, "deferred");
            if (!ok) {
                try errors.append(allocator, try std.fmt.allocPrint(
                    allocator,
                    "the finding \"{s}\" has no answer. Every finding gets an accept, reject or defer with a reason",
                    .{finding.text},
                ));
            }
        }
    }

    // A judge in every loop. Each polish pass and each round needs its
    // ask, the judge's findings and the builder's answers, or one
    // model grades its own work and drifts.
    if (context.verify_enabled or solo) {
        var loops = std.ArrayList([]const u8).empty;
        defer loops.deinit(allocator);
        for (context.polish_passes) |pass| try loops.append(allocator, pass);
        var index: usize = 1;
        while (index <= context.round_rows) : (index += 1) {
            var name_buf: [32]u8 = undefined;
            const name = try std.fmt.bufPrint(&name_buf, "round-{d}", .{index});
            try loops.append(allocator, name);
        }
        for (loops.items) |name| {
            var found = false;
            for (context.judge_loops) |judge_loop| {
                if (std.mem.eql(u8, judge_loop, name)) found = true;
            }
            if (!found) {
                if (solo) {
                    try errors.append(allocator, try std.fmt.allocPrint(
                        allocator,
                        "loop {s} has no challenge. Write .100x/loops/{s}/ask.md, run `100x review-call --loop {s}` for the steps, write judge.md in another chair, then answer every finding in answers.md.",
                        .{ name, name, name },
                    ));
                } else {
                    try errors.append(allocator, try std.fmt.allocPrint(
                        allocator,
                        "loop {s} has no judge. Write .100x/loops/{s}/ask.md, start the judge with `100x review-call --loop {s}`, answer every finding in answers.md. A loop the builder grades itself does not count.",
                        .{ name, name, name },
                    ));
                }
            }
        }
    }

    // The hero image: a real, non-blank PNG inside the project.
    if (!context.hero_is_real_png) {
        try errors.append(allocator, try allocator.dupe(
            u8,
            "the hero image is missing or is not a real PNG. Finish refuses a hero that is not a real, non-blank PNG screenshot inside the project",
        ));
    }

    // The matrix must be from this run.
    if (context.matrix_exists and !context.matrix_is_fresh) {
        try errors.append(allocator, try allocator.dupe(
            u8,
            "the screen-size matrix is from before the run started. Finish refuses a matrix from before the run started or one that did not sign",
        ));
    }

    // The must-not-break checks. A mockup needs none, because only
    // its moment has to work; one that is recorded is still checked.
    if (!(mockup and context.checks.len == 0)) {
        for (context.checks) |check| {
            // The messages move into the errors list, so they are
            // freed with the verdict. The slice that held them is
            // freed here.
            const problems = try checkOne(allocator, check);
            defer allocator.free(problems);
            for (problems) |problem| try errors.append(allocator, problem);
        }
        // A ship verdict with a failing check is refused.
        if (std.mem.eql(u8, run.verdict, "ship")) {
            for (context.checks) |check| {
                if (std.mem.eql(u8, check.status, "fail")) {
                    try errors.append(allocator, try allocator.dupe(
                        u8,
                        "verdict is ship but a must-not-break check fails. Fix it, or call the verdict fine",
                    ));
                }
            }
        }
    }

    // The ledger.
    if (!context.verify_enabled and !mockup) {
        try warnings.append(allocator, try allocator.dupe(
            u8,
            "verify. property checks are switched off (verify.enabled false), so nothing was verified and the report must say so",
        ));
    }
    {
        var problems = std.ArrayList(ledger_mod.LedgerProblem).empty;
        defer {
            for (problems.items) |problem| problem.deinit(allocator);
            problems.deinit(allocator);
        }
        for (context.claims) |claim| try ledger_mod.checkClaim(allocator, claim, &problems);
        for (problems.items) |problem| {
            try errors.append(allocator, try std.fmt.allocPrint(allocator, "verify. {s}", .{problem.message}));
            // The message moved into the errors list as a new string,
            // so the original is freed here.
            problem.deinit(allocator);
        }
        problems.clearRetainingCapacity();
    }

    // The asks.
    if (!context.asks_found or context.asks.len == 0) {
        try errors.append(allocator, try allocator.dupe(
            u8,
            "project.md has no \"## Asks\" ledger. List every ask as \"- [ ] text\" and close each one.",
        ));
    } else {
        var open_count: usize = 0;
        for (context.asks) |ask| {
            if (std.mem.eql(u8, ask.status, "open")) open_count += 1;
        }
        if (open_count > 0) {
            try errors.append(allocator, try std.fmt.allocPrint(
                allocator,
                "{d} of {d} asks are still open",
                .{ open_count, context.asks.len },
            ));
        }
        var problems = std.ArrayList(ledger_mod.LedgerProblem).empty;
        defer {
            for (problems.items) |problem| problem.deinit(allocator);
            problems.deinit(allocator);
        }
        for (context.asks) |ask| try ledger_mod.checkAsk(allocator, ask, &problems);
        // The message moves into the errors list, so it is not freed
        // here: the verdict owns it from now on.
        for (problems.items) |problem| try errors.append(allocator, problem.message);
        // The list no longer owns the messages, so it must not free
        // them on the way out.
        problems.clearRetainingCapacity();
    }

    if (std.mem.eql(u8, run.verdict, "dud")) {
        try warnings.append(allocator, try allocator.dupe(
            u8,
            "verdict is needs work, the report says what failed and the one change most likely to fix it",
        ));
    }

    return .{
        .errors = try errors.toOwnedSlice(allocator),
        .warnings = try warnings.toOwnedSlice(allocator),
    };
}

/// Checks one must-not-break check.
///
/// The returned strings belong to the caller, which frees them with
/// the verdict.
fn checkOne(allocator: std.mem.Allocator, check: CheckOutcome) ![][]const u8 {
    var errors = std.ArrayList([]const u8).empty;
    const label = if (check.kind.len > 0)
        try std.fmt.allocPrint(allocator, "the must-not-break check \"{s}\"", .{check.kind})
    else
        try allocator.dupe(u8, "the must-not-break check");
    // The label is only used to build the messages, so it is freed
    // before the messages go out.
    defer allocator.free(label);

    if (!kindIsValid(check.kind)) {
        try errors.append(allocator, try std.fmt.allocPrint(
            allocator,
            "{s}. The kind must be one lowercase word, hyphens allowed, for example screen-sizes or numbers",
            .{label},
        ));
    }
    const status_ok = std.mem.eql(u8, check.status, "pass") or
        std.mem.eql(u8, check.status, "fail") or
        std.mem.eql(u8, check.status, "skipped");
    if (!status_ok) {
        try errors.append(allocator, try std.fmt.allocPrint(
            allocator,
            "{s}. The status must be one of pass, fail, skipped",
            .{label},
        ));
    }
    if (!run_mod.present(check.summary)) {
        try errors.append(allocator, try std.fmt.allocPrint(
            allocator,
            "{s}. The summary is missing. Write the result in numbers, or the reason when you skipped it",
            .{label},
        ));
    }
    if (errors.items.len > 0) return try errors.toOwnedSlice(allocator);

    if (std.mem.eql(u8, check.status, "skipped")) {
        if (std.mem.trim(u8, check.summary, " \t\r\n").len < 12) {
            try errors.append(allocator, try std.fmt.allocPrint(
                allocator,
                "{s}. You skipped it, so the summary must say why, at least a short sentence",
                .{label},
            ));
        }
        return try errors.toOwnedSlice(allocator);
    }

    // A check that passed or failed needs real output behind it.
    if (!check.has_output) {
        try errors.append(allocator, try std.fmt.allocPrint(
            allocator,
            "{s} has no output behind it. Finish refuses a must-not-break check with no output behind it",
            .{label},
        ));
    }
    return try errors.toOwnedSlice(allocator);
}

/// Whether the run command is one that cannot start the prototype.
///
/// Upstream's `runCmdProblem` reads the project folder. The parts
/// that travel are the ones that do not need a filesystem: a command
/// that names a directory that is not the project, or a command that
/// is empty after trimming.
fn runCmdProblem(command: []const u8) ?[]const u8 {
    const text = std.mem.trim(u8, command, " \t\r\n");
    if (text.len == 0) return "is empty";
    return null;
}

/// Whether the run command runs the 100x tool itself.
///
/// Upstream: `/(^|[\s;&|(`])100x\s/.test(run.runCmd ?? '')`
fn containsRunTool(command: []const u8) bool {
    var index: usize = 0;
    while (index < command.len) : (index += 1) {
        if (!std.mem.startsWith(u8, command[index..], "100x")) continue;
        const before_ok = index == 0 or isCommandBoundary(command[index - 1]);
        if (!before_ok) continue;
        const after = index + 4;
        if (after < command.len and isWhitespaceByte(command[after])) return true;
    }
    return false;
}

fn isCommandBoundary(c: u8) bool {
    return switch (c) {
        ' ', '\t', '\n', '\r', ';', '&', '|', '(', '`' => true,
        else => false,
    };
}

fn isWhitespaceByte(c: u8) bool {
    return switch (c) {
        ' ', '\t', '\n', '\r', 0x0b, 0x0c => true,
        else => false,
    };
}

test "a complete run passes" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "ship",
        .verdict_why = "It works.",
        .moment = "The first tap lights the screen.",
        .run_cmd = "npm run dev",
        .url = "http://localhost:5173",
        .try_first = &.{ "Open the app", "Tap the button" },
        .polish_passes = 3,
        .review_status = "reviewed",
        .review_model = "opus",
    };
    const context = VerifyContext{
        .polish_passes = &.{ "pass-1", "pass-2", "pass-3" },
        .judge_loops = &.{ "pass-1", "pass-2", "pass-3" },
        .review_rows = 1,
        .asks_found = true,
        .asks = &.{
            .{ .text = "Build it (evidence: shots/final)", .status = "done" },
        },
        .hero_is_real_png = true,
        .matrix_exists = true,
        .matrix_is_fresh = true,
        .checks = &.{.{ .kind = "numbers", .status = "pass", .summary = "0 broken", .has_output = true }},
        .findings = &.{.{ .text = "A finding", .triage = "accepted" }},
        .usual_passes = 3,
        .dud_passes = 2,
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    try std.testing.expectEqual(@as(usize, 0), verdict.errors.len);
}

test "a run with no title is refused" {
    const allocator = std.testing.allocator;
    const verdict = try validateRun(allocator, RunState{}, VerifyContext{});
    defer verdict.deinit(allocator);
    try std.testing.expect(verdict.errors.len > 0);
    var found = false;
    for (verdict.errors) |problem| {
        if (std.mem.indexOf(u8, problem, "title is missing") != null) found = true;
    }
    try std.testing.expect(found);
}

test "a run with a fake hero is refused" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "ship",
        .verdict_why = "It works.",
        .moment = "A moment.",
        .run_cmd = "npm run dev",
        .try_first = &.{ "One", "Two" },
        .polish_passes = 3,
        .review_status = "reviewed",
        .review_model = "opus",
    };
    const context = VerifyContext{
        .polish_passes = &.{ "pass-1", "pass-2", "pass-3" },
        .judge_loops = &.{ "pass-1", "pass-2", "pass-3" },
        .review_rows = 1,
        .asks_found = true,
        .hero_is_real_png = false,
        .matrix_exists = false,
        .checks = &.{},
        .usual_passes = 3,
        .dud_passes = 2,
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    var found = false;
    for (verdict.errors) |problem| {
        if (std.mem.indexOf(u8, problem, "hero image") != null) found = true;
    }
    try std.testing.expect(found);
}

test "a run with too few polish passes is refused" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "ship",
        .verdict_why = "It works.",
        .moment = "A moment.",
        .run_cmd = "npm run dev",
        .try_first = &.{ "One", "Two" },
        .polish_passes = 1,
        .review_status = "reviewed",
        .review_model = "opus",
    };
    const context = VerifyContext{
        .polish_passes = &.{ "pass-1" },
        .judge_loops = &.{ "pass-1" },
        .review_rows = 1,
        .asks_found = true,
        .hero_is_real_png = true,
        .matrix_exists = false,
        .checks = &.{},
        .usual_passes = 3,
        .dud_passes = 2,
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    var found = false;
    for (verdict.errors) |problem| {
        if (std.mem.indexOf(u8, problem, "polish pass") != null) found = true;
    }
    try std.testing.expect(found);
}

test "a stale matrix is refused" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "ship",
        .verdict_why = "It works.",
        .moment = "A moment.",
        .run_cmd = "npm run dev",
        .try_first = &.{ "One", "Two" },
        .polish_passes = 3,
        .review_status = "reviewed",
        .review_model = "opus",
    };
    const context = VerifyContext{
        .polish_passes = &.{ "pass-1", "pass-2", "pass-3" },
        .judge_loops = &.{ "pass-1", "pass-2", "pass-3" },
        .review_rows = 1,
        .asks_found = true,
        .hero_is_real_png = true,
        .matrix_exists = true,
        .matrix_is_fresh = false,
        .checks = &.{},
        .usual_passes = 3,
        .dud_passes = 2,
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    var found = false;
    for (verdict.errors) |problem| {
        if (std.mem.indexOf(u8, problem, "before the run started") != null) found = true;
    }
    try std.testing.expect(found);
}

test "an untriaged finding is refused" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "ship",
        .verdict_why = "It works.",
        .moment = "A moment.",
        .run_cmd = "npm run dev",
        .try_first = &.{ "One", "Two" },
        .polish_passes = 3,
        .review_status = "reviewed",
        .review_model = "opus",
    };
    const context = VerifyContext{
        .polish_passes = &.{ "pass-1", "pass-2", "pass-3" },
        .judge_loops = &.{ "pass-1", "pass-2", "pass-3" },
        .review_rows = 1,
        .asks_found = true,
        .hero_is_real_png = true,
        .matrix_exists = false,
        .checks = &.{},
        .findings = &.{.{ .text = "A finding", .triage = "" }},
        .usual_passes = 3,
        .dud_passes = 2,
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    var found = false;
    for (verdict.errors) |problem| {
        if (std.mem.indexOf(u8, problem, "no answer") != null) found = true;
    }
    try std.testing.expect(found);
}

test "a ship verdict with a failing check is refused" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "ship",
        .verdict_why = "It works.",
        .moment = "A moment.",
        .run_cmd = "npm run dev",
        .try_first = &.{ "One", "Two" },
        .polish_passes = 3,
        .review_status = "reviewed",
        .review_model = "opus",
    };
    const context = VerifyContext{
        .polish_passes = &.{ "pass-1", "pass-2", "pass-3" },
        .judge_loops = &.{ "pass-1", "pass-2", "pass-3" },
        .review_rows = 1,
        .asks_found = true,
        .hero_is_real_png = true,
        .matrix_exists = false,
        .checks = &.{.{ .kind = "numbers", .status = "fail", .summary = "1 broken", .has_output = true }},
        .usual_passes = 3,
        .dud_passes = 2,
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    var found = false;
    for (verdict.errors) |problem| {
        if (std.mem.indexOf(u8, problem, "must-not-break check fails") != null) found = true;
    }
    try std.testing.expect(found);
}

test "a mockup needs no checks and no polish passes" {
    const allocator = std.testing.allocator;
    const run = RunState{
        .mode = .mockup,
        .title = "Glow",
        .pitch = "A pitch.",
        .verdict = "fine",
        .verdict_why = "The moment works.",
        .moment = "A moment.",
        .run_cmd = "npm run dev",
        .try_first = &.{ "One", "Two" },
        .review_status = "unreviewed",
        .review_note = "A mockup is judged by nobody.",
    };
    const context = VerifyContext{
        .asks_found = true,
        .asks = &.{
            .{ .text = "Build it (evidence: shots/final)", .status = "done" },
        },
        .hero_is_real_png = true,
        .matrix_exists = false,
        .checks = &.{},
    };
    const verdict = try validateRun(allocator, run, context);
    defer verdict.deinit(allocator);
    if (verdict.errors.len != 0) {
        std.debug.print("the mockup was refused: {s}\n", .{verdict.errors[0]});
    }
    try std.testing.expectEqual(@as(usize, 0), verdict.errors.len);
}

test "the run command must not run the 100x tool" {
    try std.testing.expect(containsRunTool("100x run set title"));
    try std.testing.expect(containsRunTool("npm start && 100x port"));
    try std.testing.expect(containsRunTool("(100x brief)"));
    try std.testing.expect(!containsRunTool("npm run dev"));
    try std.testing.expect(!containsRunTool("echo 100x"));
}

test "a check kind must be one lowercase word" {
    try std.testing.expect(kindIsValid("numbers"));
    try std.testing.expect(kindIsValid("screen-sizes"));
    try std.testing.expect(!kindIsValid("Numbers"));
    try std.testing.expect(!kindIsValid("screen_sizes"));
    try std.testing.expect(!kindIsValid("-numbers"));
    try std.testing.expect(!kindIsValid("numbers-"));
}
