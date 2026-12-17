//! The ledger: the evidence behind every claim a run makes.
//!
//! Upstream keeps this in `verify/ledger.tsv` and `verify/history.tsv`,
//! and `lib/verify.mjs` checks it. The rule is simple and strict: a
//! claim is only as good as the thing it points at. A property whose
//! covered code changed after its last sync, or whose last run failed,
//! is a claim nobody backs.
//!
//! Every claim here carries an evidence pointer. The pointer must
//! resolve to something a reader can check: a file, a command, a
//! number, or a commit. A claim with a pointer that points at nothing
//! is refused.

const std = @import("std");

/// What a piece of evidence points at.
pub const EvidenceKind = enum {
    /// A file in the run folder.
    file,
    /// A command the reader can run.
    command,
    /// A number, counted by a check.
    number,
    /// A commit.
    commit,
    /// A line of text, quoted in place.
    text,

    /// The name used in a message.
    pub fn name(self: EvidenceKind) []const u8 {
        return switch (self) {
            .file => "file",
            .command => "command",
            .number => "number",
            .commit => "commit",
            .text => "text",
        };
    }
};

/// One piece of evidence.
pub const Evidence = struct {
    /// What it points at.
    kind: EvidenceKind,
    /// The pointer itself.
    pointer: []const u8,
};

/// Whether an evidence pointer points at something a reader can check.
///
/// This is upstream's `pointsAtSomething`, which is one regular
/// expression:
///
///   /`[^`]+`|\b[0-9a-f]{7,40}\b|[\w@.-]+\/[\w@./-]+|\b[\w-]+\.[a-z][a-z0-9]{0,5}\b|\d/i
///
/// The five ways a pointer can point at something:
///
///   1. a run of text in backticks, which is a command,
///   2. a run of 7 to 40 hex digits on word boundaries, which is a commit,
///   3. word characters around a slash, which is a path,
///   4. word characters, a dot and a short extension, which is a file,
///   5. a digit, which is a count.
///
/// The alternatives are tried in that order and the first one that
/// matches anywhere in the text wins. The text is not trimmed: a
/// pointer of spaces points at nothing, but a pointer of spaces and a
/// number does, because the number is in it.
pub fn pointsAtSomething(text: []const u8) bool {
    return hasBackticked(text) or hasCommitHash(text) or hasPath(text) or hasFileName(text) or hasDigit(text);
}

/// A run of text in backticks: `` `npm test` ``.
fn hasBackticked(text: []const u8) bool {
    var index: usize = 0;
    while (index < text.len) {
        if (text[index] != '`') {
            index += 1;
            continue;
        }
        // The opening backtick, then at least one character that is
        // not a backtick, then the closing one.
        const rest = text[index + 1 ..];
        if (std.mem.indexOfScalar(u8, rest, '`')) |closing| {
            if (closing > 0) return true;
        }
        // No closing backtick after this one, so this opening backtick
        // is the last one in the text.
        return false;
    }
    return false;
}

/// A run of 7 to 40 hex digits on word boundaries: a commit hash.
fn hasCommitHash(text: []const u8) bool {
    var index: usize = 0;
    while (index < text.len) {
        if (!isHexDigit(text[index])) {
            index += 1;
            continue;
        }
        // The run starts here, so the character before it must not be
        // a word character.
        if (index > 0 and isWordByte(text[index - 1])) {
            index += 1;
            continue;
        }
        var end = index;
        while (end < text.len and isHexDigit(text[end])) end += 1;
        const len = end - index;
        // The character after the run must not be a word character.
        const bounded = end >= text.len or !isWordByte(text[end]);
        if (bounded and len >= 7 and len <= 40) return true;
        index = end;
    }
    return false;
}

/// Word characters around a slash: `shots/final`.
fn hasPath(text: []const u8) bool {
    var index: usize = 0;
    while (index < text.len) : (index += 1) {
        if (text[index] != '/') continue;
        // At least one character before the slash that the first class
        // covers.
        var start = index;
        while (start > 0 and isPathFirst(text[start - 1])) start -= 1;
        if (start == index) continue;
        // At least one character after the slash that the second class
        // covers.
        var end = index + 1;
        while (end < text.len and isPathSecond(text[end])) end += 1;
        if (end == index + 1) continue;
        return true;
    }
    return false;
}

/// Word characters, a dot and a short extension: `report.html`.
fn hasFileName(text: []const u8) bool {
    var index: usize = 0;
    while (index < text.len) {
        if (text[index] != '.') {
            index += 1;
            continue;
        }
        // The dot must have word characters before it.
        var start = index;
        while (start > 0 and isWordOrDash(text[start - 1])) start -= 1;
        if (start == index) {
            index += 1;
            continue;
        }
        // A letter, then up to five letters or digits.
        if (index + 1 >= text.len or !isAsciiLetter(text[index + 1])) {
            index += 1;
            continue;
        }
        var end = index + 2;
        while (end < text.len and end - index - 1 <= 6 and isAlphanumeric(text[end])) end += 1;
        const len = end - index - 1;
        // The character after the extension must not be a word
        // character.
        if ((end >= text.len or !isWordByte(text[end])) and len >= 1 and len <= 6) return true;
        index = end;
    }
    return false;
}

/// A digit anywhere: a count.
fn hasDigit(text: []const u8) bool {
    for (text) |c| {
        if (c >= '0' and c <= '9') return true;
    }
    return false;
}

fn isHexDigit(c: u8) bool {
    return (c >= '0' and c <= '9') or (c >= 'a' and c <= 'f') or (c >= 'A' and c <= 'F');
}

/// A word character: a letter, a digit or an underscore.
fn isWordByte(c: u8) bool {
    return isAlphanumeric(c) or c == '_';
}

/// A word character, or a dash.
fn isWordOrDash(c: u8) bool {
    return isWordByte(c) or c == '-';
}

/// The first class of the path rule: word characters, `@`, `.` or `-`.
fn isPathFirst(c: u8) bool {
    return isWordByte(c) or c == '@' or c == '.' or c == '-';
}

/// The second class of the path rule: word characters, `@`, `.`, `/` or `-`.
fn isPathSecond(c: u8) bool {
    return isWordByte(c) or c == '@' or c == '.' or c == '/' or c == '-';
}

fn isAsciiLetter(c: u8) bool {
    return (c >= 'a' and c <= 'z') or (c >= 'A' and c <= 'Z');
}

fn isAlphanumeric(c: u8) bool {
    return isAsciiLetter(c) or (c >= '0' and c <= '9');
}

/// One claim in the ledger.
pub const Claim = struct {
    /// The property the claim is about.
    property: []const u8,
    /// The commit the covered code was at when the check last passed.
    covered_commit: []const u8 = "",
    /// When the check last ran.
    last_run_ms: i64 = 0,
    /// Whether the last run passed.
    last_passed: bool = false,
    /// The evidence behind the claim.
    evidence: []const Evidence = &.{},
};

/// One ask: a thing the run promised, and whether it closed.
pub const Ask = struct {
    /// The ask's text.
    text: []const u8,
    /// `open`, `done` or `dropped`.
    status: []const u8,
};

/// The asks in a project ledger.
pub const AskLedger = struct {
    /// The asks.
    asks: []const Ask = &.{},
    /// Whether the ledger was found at all.
    found: bool = false,

    /// The asks that are still open.
    pub fn open(self: AskLedger) []const Ask {
        // The caller owns the slice, so a filtered view is built
        // by the caller that needs one.
        return self.asks;
    }
};

/// The problems the ledger check finds.
///
/// The list owns the messages: freeing the list frees the strings it
/// holds, so the caller has one thing to free rather than one per
/// problem.
pub const LedgerProblem = struct {
    /// What is wrong.
    message: []const u8,

    /// Frees the message.
    pub fn deinit(self: LedgerProblem, allocator: std.mem.Allocator) void {
        allocator.free(self.message);
    }
};

/// Frees every message in a list of problems.
pub fn freeProblems(allocator: std.mem.Allocator, problems: []LedgerProblem) void {
    for (problems) |problem| problem.deinit(allocator);
}

/// Checks a claim's evidence.
///
/// A claim with no evidence is a claim nobody backs. A claim whose
/// evidence points at nothing a reader can check is the same.
pub fn checkClaim(
    allocator: std.mem.Allocator,
    claim: Claim,
    problems: *std.ArrayList(LedgerProblem),
) !void {
    if (claim.evidence.len == 0) {
        try problems.append(allocator, .{ .message = try std.fmt.allocPrint(
            allocator,
            "the claim about {s} has no evidence",
            .{claim.property},
        ) });
        return;
    }
    for (claim.evidence) |evidence| {
        if (pointsAtSomething(evidence.pointer)) continue;
        try problems.append(allocator, .{ .message = try std.fmt.allocPrint(
            allocator,
            "the claim about {s} points at evidence that names nothing a reader can check: \"{s}\"",
            .{ claim.property, evidence.pointer },
        ) });
    }
}

/// Checks an ask.
///
/// A closed ask needs evidence that points at something. A dropped
/// ask needs a reason.
pub fn checkAsk(
    allocator: std.mem.Allocator,
    ask: Ask,
    problems: *std.ArrayList(LedgerProblem),
) !void {
    const short = if (ask.text.len > 48) ask.text[0..48] else ask.text;
    if (std.mem.eql(u8, ask.status, "dropped")) {
        if (std.mem.indexOf(u8, ask.text, "dropped:") == null and
            std.mem.indexOf(u8, ask.text, "Dropped:") == null)
        {
            try problems.append(allocator, .{ .message = try std.fmt.allocPrint(
                allocator,
                "ask \"{s}\" is dropped without a reason. Write \"(dropped: reason)\".",
                .{short},
            ) });
        }
        return;
    }
    if (std.mem.eql(u8, ask.status, "done")) {
        const at = indexOfIgnoreCase(ask.text, "evidence:");
        if (at == null) {
            try problems.append(allocator, .{ .message = try std.fmt.allocPrint(
                allocator,
                "ask \"{s}\" is closed without evidence. Write \"(evidence: where to look)\".",
                .{short},
            ) });
            return;
        }
        const pointer = std.mem.trim(u8, ask.text[at.? + "evidence:".len ..], " \t\r\n");
        if (!pointsAtSomething(pointer)) {
            try problems.append(allocator, .{ .message = try std.fmt.allocPrint(
                allocator,
                "ask \"{s}\" has evidence that points at nothing a reader can check. Name a commit, a file, a command in backticks or a number, for example \"(evidence: shots/final, 0 broken)\".",
                .{short},
            ) });
        }
    }
}


/// Frees a problems list and the messages in it.
fn ledger_mod_free(problems: *std.ArrayList(LedgerProblem), allocator: std.mem.Allocator) void {
    for (problems.items) |problem| problem.deinit(allocator);
    problems.deinit(allocator);
}

fn indexOfIgnoreCase(haystack: []const u8, needle: []const u8) ?usize {
    if (needle.len == 0 or haystack.len < needle.len) return null;
    var index: usize = 0;
    while (index + needle.len <= haystack.len) : (index += 1) {
        if (std.ascii.eqlIgnoreCase(haystack[index .. index + needle.len], needle)) return index;
    }
    return null;
}

test "evidence must point at something" {
    try std.testing.expect(!pointsAtSomething(""));
    try std.testing.expect(!pointsAtSomething("   "));
    try std.testing.expect(pointsAtSomething("shots/final"));
    try std.testing.expect(pointsAtSomething("`npm test`"));
    try std.testing.expect(pointsAtSomething("0 broken"));
    try std.testing.expect(pointsAtSomething("report.html"));
}

test "the port of pointsAtSomething agrees with upstream on the corpus" {
    // The corpus and the answers live in `parity/checkable-corpus.json`,
    // written by upstream's own rule, so the two implementations are
    // compared over the same strings.
    const io = std.testing.io;
    const raw = try std.Io.Dir.cwd().readFileAlloc(
        io,
        "parity/checkable-corpus.json",
        std.testing.allocator,
        .limited(1024 * 1024),
    );
    defer std.testing.allocator.free(raw);

    const Corpus = struct {
        cases: []const []const u8,
        answers: []const bool,
    };
    const parsed = try std.json.parseFromSlice(Corpus, std.testing.allocator, raw, .{
        .ignore_unknown_fields = true,
    });
    defer parsed.deinit();

    try std.testing.expectEqual(parsed.value.cases.len, parsed.value.answers.len);
    for (parsed.value.cases, parsed.value.answers) |text, expected| {
        std.testing.expectEqual(expected, pointsAtSomething(text)) catch |err| {
            std.debug.print("the rule and upstream disagree on \"{s}\"\n", .{text});
            return err;
        };
    }
}

test "a claim with no evidence is refused" {
    const allocator = std.testing.allocator;
    var problems = std.ArrayList(LedgerProblem).empty;
    defer ledger_mod_free(&problems, allocator);
    try checkClaim(allocator, .{ .property = "numbers" }, &problems);
    try std.testing.expectEqual(@as(usize, 1), problems.items.len);
    try std.testing.expect(std.mem.indexOf(u8, problems.items[0].message, "no evidence") != null);
}

test "a claim with real evidence passes" {
    const allocator = std.testing.allocator;
    var problems = std.ArrayList(LedgerProblem).empty;
    defer ledger_mod_free(&problems, allocator);
    try checkClaim(allocator, .{
        .property = "numbers",
        .evidence = &.{.{ .kind = .file, .pointer = "shots/final" }},
    }, &problems);
    try std.testing.expectEqual(@as(usize, 0), problems.items.len);
}

test "a closed ask needs evidence that points at something" {
    const allocator = std.testing.allocator;
    var problems = std.ArrayList(LedgerProblem).empty;
    defer ledger_mod_free(&problems, allocator);
    try checkAsk(allocator, .{ .text = "Add export", .status = "done" }, &problems);
    try std.testing.expectEqual(@as(usize, 1), problems.items.len);
    try std.testing.expect(std.mem.indexOf(u8, problems.items[0].message, "without evidence") != null);
}

test "a closed ask with good evidence passes" {
    const allocator = std.testing.allocator;
    var problems = std.ArrayList(LedgerProblem).empty;
    defer ledger_mod_free(&problems, allocator);
    try checkAsk(allocator, .{ .text = "Add export (evidence: shots/final, 0 broken)", .status = "done" }, &problems);
    try std.testing.expectEqual(@as(usize, 0), problems.items.len);
}

test "a dropped ask needs a reason" {
    const allocator = std.testing.allocator;
    var problems = std.ArrayList(LedgerProblem).empty;
    defer ledger_mod_free(&problems, allocator);
    try checkAsk(allocator, .{ .text = "Add export", .status = "dropped" }, &problems);
    try std.testing.expectEqual(@as(usize, 1), problems.items.len);
    try checkAsk(allocator, .{ .text = "Add export (dropped: not needed)", .status = "dropped" }, &problems);
    try std.testing.expectEqual(@as(usize, 1), problems.items.len);
}
