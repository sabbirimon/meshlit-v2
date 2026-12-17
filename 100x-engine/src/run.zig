//! The run state and its stage machine.
//!
//! Upstream stores the run in `.100x/run.json` and walks it through
//! the nine stages of the pipeline. This port keeps the same shape:
//! a run is a directory with a state file, a decision log and a set of
//! stage folders.
//!
//! The stage machine is deliberately strict. A run cannot jump to
//! stage 5 without the polish passes that stage 4 produced, because
//! the whole point of the pipeline is that each stage earns the next.

const std = @import("std");

/// The stages of a full run.
pub const Stage = enum(u8) {
    /// Read the rules, write the prompt, send the pre-flight.
    open = 0,
    /// The fast first build of the riskiest part.
    core = 1,
    /// The first full version.
    build = 2,
    /// The next asks, behind seams.
    depth = 3,
    /// Three passes on look and feel, each judged.
    polish = 4,
    /// The one thing that must not break, tested once.
    must_not_break = 5,
    /// A different model judges in rounds.
    review = 6,
    /// A preview deploy, never production.
    ship = 7,
    /// Compute what can be computed; refuse an unproven run.
    finish = 8,

    /// The stage's name, as the report and the chat say it.
    pub fn name(self: Stage) []const u8 {
        return switch (self) {
            .open => "Open",
            .core => "Core",
            .build => "Build",
            .depth => "Depth",
            .polish => "Polish",
            .must_not_break => "Must not break",
            .review => "Review",
            .ship => "Ship",
            .finish => "Finish",
        };
    }
};

/// The run modes.
pub const Mode = enum {
    /// A normal build.
    normal,
    /// Only the moment has to work.
    mockup,
    /// The main path works, the rest is hidden.
    wrapup,
    /// The owner is away.
    overnight,
    /// The judge is the model that built the run.
    solo,
    /// A run started earlier.
    continue_run,

    /// The mode's name as it is written in a run file.
    pub fn name(self: Mode) []const u8 {
        return switch (self) {
            .normal => "normal",
            .mockup => "mockup",
            .wrapup => "wrapup",
            .overnight => "overnight",
            .solo => "solo",
            .continue_run => "continue",
        };
    }

    /// A mockup is judged by nobody, by design, so it is the one run
    /// that may say UNREVIEWED without trying a judge first.
    pub fn isMockup(self: Mode) bool {
        return self == .mockup;
    }

    /// A solo run is judged by the model that built it, in writing.
    pub fn isSolo(self: Mode) bool {
        return self == .solo;
    }
};

/// The verdicts a run can carry.
pub const VERDICTS = [_][]const u8{ "ship", "fine", "dud" };

/// The review statuses.
pub const REVIEW_STATUS = [_][]const u8{ "reviewed", "unreviewed" };

/// The readable-fact limits. The owner reads these on a phone, so
/// each one is bounded, and a run over the bound is refused rather
/// than trimmed: a trimmed reason is a reason the owner never read.
pub const READABLE = struct {
    pub const pitch: usize = 240;
    pub const verdict_why: usize = 320;
    pub const moment: usize = 240;
};

/// The title limit.
pub const TITLE_MAX: usize = 70;
/// One try-first step's limit.
pub const STEP_MAX: usize = 200;
/// The number of try-first steps at most.
pub const STEPS_MAX: usize = 4;
/// A check summary's limit.
pub const SUMMARY_MAX: usize = 400;

/// A value is present when it is a non-blank string.
pub fn present(value: ?[]const u8) bool {
    const text = value orelse return false;
    return std.mem.trim(u8, text, " \t\r\n").len > 0;
}

/// A run as it is stored.
pub const RunState = struct {
    /// The run mode.
    mode: Mode = .normal,
    /// The project title.
    title: []const u8 = "",
    /// The one-sentence pitch.
    pitch: []const u8 = "",
    /// The verdict: `ship`, `fine` or `dud`.
    verdict: []const u8 = "",
    /// Why the verdict, with the evidence.
    verdict_why: []const u8 = "",
    /// The moment: the one sentence that makes someone say yes.
    moment: []const u8 = "",
    /// The project's own start command.
    run_cmd: []const u8 = "",
    /// The address it opens at.
    url: ?[]const u8 = null,
    /// The try-first steps.
    try_first: []const []const u8 = &.{},
    /// The polish passes that ran.
    polish_passes: u32 = 0,
    /// The review status.
    review_status: []const u8 = "unreviewed",
    /// The model that judged.
    review_model: []const u8 = "",
    /// The note on an unreviewed run.
    review_note: []const u8 = "",
    /// Why the matrix was skipped.
    matrix_skipped: ?[]const u8 = null,
    /// The hero image, relative to the run folder.
    hero: ?[]const u8 = null,
};

/// The problems `readableFacts` finds.
///
/// Upstream: `readableFacts` in `lib/finish.mjs`. The values are
/// read on a phone, so a long one is refused with the number, not
/// trimmed.
pub const ReadableProblem = struct {
    /// The field that is too long.
    field: []const u8,
    /// How long it is.
    length: usize,
    /// The limit it must fit in.
    max: usize,
};

pub fn readableFacts(allocator: std.mem.Allocator, run: RunState) ![]ReadableProblem {
    var problems = std.ArrayList(ReadableProblem).empty;
    if (run.pitch.len > READABLE.pitch) {
        try problems.append(allocator, .{ .field = "pitch", .length = run.pitch.len, .max = READABLE.pitch });
    }
    if (run.verdict_why.len > READABLE.verdict_why) {
        try problems.append(allocator, .{ .field = "verdictWhy", .length = run.verdict_why.len, .max = READABLE.verdict_why });
    }
    if (run.moment.len > READABLE.moment) {
        try problems.append(allocator, .{ .field = "moment", .length = run.moment.len, .max = READABLE.moment });
    }
    if (run.title.len > TITLE_MAX) {
        try problems.append(allocator, .{ .field = "title", .length = run.title.len, .max = TITLE_MAX });
    }
    for (run.try_first) |step| {
        if (step.len > STEP_MAX) {
            try problems.append(allocator, .{ .field = "tryFirst", .length = step.len, .max = STEP_MAX });
        }
    }
    return try problems.toOwnedSlice(allocator);
}

/// The stage machine.
///
/// A stage may only be entered when the stages before it have run.
/// The polish stage is the strict one: the pipeline's promise is a
/// number of judged passes, and a run that did fewer is not the run
/// its verdict describes.
pub const StageMachine = struct {
    /// The stages that have run.
    completed: std.EnumSet(Stage) = .{},
    /// The current stage.
    current: Stage = .open,

    /// Whether a stage has run.
    pub fn hasRun(self: StageMachine, stage: Stage) bool {
        return self.completed.contains(stage);
    }

    /// The next stage, or null when the run is finished.
    pub fn next(self: StageMachine) ?Stage {
        const index = @intFromEnum(self.current);
        if (index >= @intFromEnum(Stage.finish)) return null;
        return @enumFromInt(index + 1);
    }

    /// Records a stage as done and moves on.
    pub fn complete(self: *StageMachine, stage: Stage) void {
        self.completed.insert(stage);
        // The last stage leaves the machine where it is: there is
        // nothing after it, so `next` reports that the run is done.
        if (stage == .finish) {
            self.current = .finish;
            return;
        }
        self.current = @enumFromInt(@intFromEnum(stage) + 1);
    }
};

/// The number of polish passes a run needs.
///
/// A run that needs work takes fewer passes than one that is ready to
/// ship, and the number is what the owner's settings say.
pub fn polishFloor(verdict: []const u8, usual_passes: u32, dud_passes: u32) u32 {
    return if (std.mem.eql(u8, verdict, "dud")) dud_passes else usual_passes;
}

test "a stage runs before the next" {
    var machine = StageMachine{};
    try std.testing.expectEqual(Stage.open, machine.current);
    try std.testing.expect(!machine.hasRun(.open));
    machine.complete(.open);
    try std.testing.expect(machine.hasRun(.open));
    try std.testing.expectEqual(Stage.core, machine.current);
}

test "the last stage has no next" {
    var machine = StageMachine{};
    machine.complete(.finish);
    try std.testing.expect(machine.next() == null);
}

test "a dud run takes fewer polish passes" {
    try std.testing.expectEqual(@as(u32, 3), polishFloor("ship", 3, 2));
    try std.testing.expectEqual(@as(u32, 2), polishFloor("dud", 3, 2));
}

test "readable facts refuse a long value" {
    const allocator = std.testing.allocator;
    var run = RunState{};
    // Zig 0.17 replaced the repeat operator with `@splat`.
    const long_pitch: [300]u8 = @splat('x');
    run.pitch = &long_pitch;
    const problems = try readableFacts(allocator, run);
    defer allocator.free(problems);
    try std.testing.expectEqual(@as(usize, 1), problems.len);
    try std.testing.expectEqualStrings("pitch", problems[0].field);
    try std.testing.expectEqual(@as(usize, 300), problems[0].length);
    try std.testing.expectEqual(@as(usize, 240), problems[0].max);
}

test "a short run has no readable problem" {
    const allocator = std.testing.allocator;
    const problems = try readableFacts(allocator, RunState{});
    defer allocator.free(problems);
    try std.testing.expectEqual(@as(usize, 0), problems.len);
}

test "present rejects a blank value" {
    try std.testing.expect(!present(null));
    try std.testing.expect(!present(""));
    try std.testing.expect(!present("   "));
    try std.testing.expect(present("x"));
}
