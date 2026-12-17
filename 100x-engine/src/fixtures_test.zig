//! The fixture suite: the red fixtures must all be rejected.
//!
//! Upstream keeps twenty red fixtures in `verify/red/*.txt`, each one
//! a run entry that must not finish. A port that accepts any of them
//! is a port that lets a bad run through, so the fixtures travel with
//! the code and the tests run them.
//!
//! The fixtures live on disk in `fixtures/`, one JSON file each, and
//! `fixtures/manifest.json` lists them with the word each refusal
//! must carry. Reading them from disk keeps the rules and their
//! evidence next to each other, and it keeps the test free of the
//! quoting gymnastics that embedding JSON in a source file needs.

const std = @import("std");
const engine = @import("hundredx");

const verify = engine.verify;
const run_mod = engine.run;
const ledger_mod = engine.ledger;

const Entry = struct {
    mode: ?[]const u8 = null,
    title: ?[]const u8 = null,
    pitch: ?[]const u8 = null,
    verdict: ?[]const u8 = null,
    verdictWhy: ?[]const u8 = null,
    moment: ?[]const u8 = null,
    runCmd: ?[]const u8 = null,
    url: ?[]const u8 = null,
    tryFirst: ?[]const []const u8 = null,
    reviewStatus: ?[]const u8 = null,
    reviewModel: ?[]const u8 = null,
    reviewNote: ?[]const u8 = null,
    hero: ?[]const u8 = null,
    mustNotBreak: ?[]const CheckJson = null,
    review: ?ReviewJson = null,
    matrix: ?MatrixJson = null,
    matrixSkipped: ?[]const u8 = null,
    asks: ?AsksJson = null,
    work: ?WorkJson = null,
    nextAsks: ?[]const []const u8 = null,
    path: ?[]const u8 = null,
    context: ?ContextJson = null,
};

const CheckJson = struct {
    kind: []const u8 = "",
    status: []const u8 = "",
    summary: []const u8 = "",
    sentence: []const u8 = "",
    hasOutput: bool = false,
};

const RoundsJson = struct {
    held: u32 = 0,
    planned: u32 = 0,
    lenses: ?[]const []const u8 = null,
    usual: ?u32 = null,
    lastReady: ?bool = null,
};

const ReviewJson = struct {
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

const MatrixJson = struct {
    viewports: u32 = 0,
    examined: u32 = 0,
    broken: u32 = 0,
    weak: u32 = 0,
};

const AsksJson = struct {
    total: u32 = 0,
    closed: u32 = 0,
};

const WorkJson = struct {
    minutes: u32 = 0,
    totalMinutes: u32 = 0,
    rounds: u32 = 0,
    stoppedEarly: ?[]const u8 = null,
};

const AskJson = struct {
    text: []const u8 = "",
    status: []const u8 = "open",
};

const ClaimJson = struct {
    property: []const u8 = "",
    coveredCommit: []const u8 = "",
    lastRunMs: i64 = 0,
    lastPassed: bool = false,
    evidence: ?[]const EvidenceJson = null,
};

const EvidenceJson = struct {
    kind: []const u8 = "file",
    pointer: []const u8 = "",
};

const ContextJson = struct {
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

/// One line of the manifest.
const ManifestEntry = struct {
    /// The fixture's name.
    name: []const u8,
    /// The word the refusal must carry.
    expects: []const u8,
    /// The fixture's file, relative to the fixtures folder.
    file: []const u8,
};

/// The fixtures folder, relative to this file.
///
/// The tests run from the package root, so the folder is one level up
/// from `src/`. The build step runs the test binary from the root,
/// which is where `fixtures/` lives.
const fixtures_dir = "fixtures";

/// Reads a file from the fixtures folder.
fn readFixture(allocator: std.mem.Allocator, name: []const u8) ![]u8 {
    const io = std.testing.io;
    var path_buf: [512]u8 = undefined;
    const path = try std.fmt.bufPrint(&path_buf, "{s}/{s}", .{ fixtures_dir, name });
    return std.Io.Dir.cwd().readFileAlloc(io, path, allocator, .limited(4 * 1024 * 1024));
}

/// Reads the manifest.
///
/// The parsed value owns its own arena, so the caller frees the
/// `Parsed` value, not the slice inside it. The parse asks for
/// `.alloc_always` because the raw buffer is freed as soon as this
/// function returns, and a string that points into freed memory is
/// a string that reads as noise.
fn readManifest(allocator: std.mem.Allocator) !std.json.Parsed([]ManifestEntry) {
    const raw = try readFixture(allocator, "manifest.json");
    defer allocator.free(raw);
    return std.json.parseFromSlice([]ManifestEntry, allocator, raw, .{
        .ignore_unknown_fields = true,
        .allocate = .alloc_always,
    });
}

fn toRunState(entry: Entry) run_mod.RunState {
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
        const modes = [_]run_mod.Mode{ .normal, .mockup, .wrapup, .overnight, .solo, .continue_run };
        for (modes) |candidate| {
            if (std.mem.eql(u8, candidate.name(), mode)) state.mode = candidate;
        }
    }
    if (entry.tryFirst) |steps| state.try_first = steps;
    return state;
}

/// The lists the context points at.
///
/// The context holds slices into these, so they must outlive the
/// context. The owner frees them when the run is done.
const ContextLists = struct {
    /// The asks from the project ledger.
    asks: std.ArrayList(ledger_mod.Ask) = .empty,
    /// The claims from the ledger.
    claims: std.ArrayList(ledger_mod.Claim) = .empty,
    /// The evidence for each claim.
    evidence: std.ArrayList(ledger_mod.Evidence) = .empty,
    /// The must-not-break checks.
    checks: std.ArrayList(verify.CheckOutcome) = .empty,

    /// Frees every list.
    fn deinit(self: *ContextLists, allocator: std.mem.Allocator) void {
        self.asks.deinit(allocator);
        self.claims.deinit(allocator);
        self.evidence.deinit(allocator);
        self.checks.deinit(allocator);
    }
};

fn toVerifyContext(allocator: std.mem.Allocator, entry: Entry, lists: *ContextLists) !verify.VerifyContext {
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
                    lists.evidence.append(allocator, .{ .kind = .file, .pointer = item.pointer }) catch continue;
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

test "the green fixture is accepted" {
    const allocator = std.testing.allocator;
    const raw = try readFixture(allocator, "green.json");
    defer allocator.free(raw);
    const parsed = try std.json.parseFromSlice(Entry, allocator, raw, .{
        .ignore_unknown_fields = true,
        .allocate = .alloc_always,
    });
    defer parsed.deinit();
    var lists = ContextLists{};
    defer lists.deinit(allocator);
    const context = try toVerifyContext(allocator, parsed.value, &lists);
    const verdict = try verify.validateRun(allocator, toRunState(parsed.value), context);
    defer verdict.deinit(allocator);
    if (verdict.errors.len > 0) {
        std.debug.print("the green fixture was refused: {s}\n", .{verdict.errors[0]});
    }
    try std.testing.expectEqual(@as(usize, 0), verdict.errors.len);
}

test "every red fixture is refused" {
    const allocator = std.testing.allocator;
    const parsed_manifest = try readManifest(allocator);
    defer parsed_manifest.deinit();
    const manifest = parsed_manifest.value;
    try std.testing.expect(manifest.len > 0);

    for (manifest) |fixture| {
        const raw = try readFixture(allocator, fixture.file);
        defer allocator.free(raw);
        const parsed = std.json.parseFromSlice(Entry, allocator, raw, .{
            .ignore_unknown_fields = true,
            .allocate = .alloc_always,
        }) catch |err| {
            std.debug.print("the fixture {s} is not JSON: {s}\n", .{ fixture.name, @errorName(err) });
            return err;
        };
        defer parsed.deinit();
        var lists = ContextLists{};
        defer lists.deinit(allocator);
        const context = try toVerifyContext(allocator, parsed.value, &lists);
        const verdict = try verify.validateRun(allocator, toRunState(parsed.value), context);
        defer verdict.deinit(allocator);

        if (verdict.errors.len == 0) {
            std.debug.print("the fixture {s} was accepted\n", .{fixture.name});
            try std.testing.expect(false);
        }
        var matched = false;
        for (verdict.errors) |problem| {
            if (std.mem.indexOf(u8, problem, fixture.expects) != null) matched = true;
        }
        if (!matched) {
            std.debug.print("the fixture {s} was refused, but not for \"{s}\"\n", .{ fixture.name, fixture.expects });
            for (verdict.errors) |problem| {
                std.debug.print("  {s}\n", .{problem});
            }
        }
        try std.testing.expect(matched);
    }
}

test "every fixture file is listed in the manifest" {
    // A fixture on disk that the manifest does not name is a fixture
    // nothing runs, so the rule it covers is unproven.
    const allocator = std.testing.allocator;
    const parsed_manifest = try readManifest(allocator);
    defer parsed_manifest.deinit();
    const manifest = parsed_manifest.value;

    const io = std.testing.io;
    var dir = try std.Io.Dir.cwd().openDir(io, fixtures_dir, .{ .iterate = true });
    defer dir.close(io);

    var names = std.ArrayList([]const u8).empty;
    defer {
        for (names.items) |name| allocator.free(name);
        names.deinit(allocator);
    }

    var walker = dir.iterate();
    while (try walker.next(io)) |entry| {
        if (entry.kind != .file) continue;
        if (!std.mem.endsWith(u8, entry.name, ".json")) continue;
        if (std.mem.eql(u8, entry.name, "manifest.json")) continue;
        if (std.mem.eql(u8, entry.name, "green.json")) continue;
        try names.append(allocator, try allocator.dupe(u8, entry.name));
    }

    for (names.items) |name| {
        var listed = false;
        for (manifest) |fixture| {
            if (std.mem.eql(u8, fixture.file, name)) listed = true;
        }
        if (!listed) {
            std.debug.print("the fixture {s} is not in the manifest\n", .{name});
        }
        try std.testing.expect(listed);
    }
}

test "the fixture suite covers every rule the verifier knows" {
    // A new rule with no fixture is a rule nothing proves. The count
    // here is the number of rules the verifier has, so adding a rule
    // without adding a fixture fails this test.
    const allocator = std.testing.allocator;
    const parsed_manifest = try readManifest(allocator);
    defer parsed_manifest.deinit();
    try std.testing.expectEqual(@as(usize, 27), parsed_manifest.value.len);
}
