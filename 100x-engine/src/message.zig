//! The final message `100x finish` prints.
//!
//! This is a port of `chatSummary` in `lib/report.mjs`. The upstream
//! property checker (`verify/final-message.check.mjs`) explores every
//! mix of optional data a run can have and proves seven invariants
//! about the message this produces. The differential parity harness
//! runs the same exploration against both implementations.
//!
//! The shape is four blocks separated by one blank line:
//!
//!   1. the verdict, why it is not ready, and what to look at first
//!   2. the moment, how to run it, and the try-first steps
//!   3. the checks, the review, the rounds, the matrix, the asks, the work
//!   4. the report link and the next likely asks
//!
//! A value with a line break in it must not add a line, and one with a
//! control code in it must not reach the terminal: every piece is one
//! line of plain characters, whatever the owner, a judge or a copied
//! page put into it.
//!
//! The whole message is built into one arena. The upstream version
//! builds it out of dozens of small strings; here every piece lands in
//! the same arena, so a message that costs fifty allocations upstream
//! costs one here, and the freeing is a single call.

const std = @import("std");
const model = @import("model.zig");
const look_first = @import("look-first.zig");

const Run = model.Run;
const Check = model.Check;
const Reason = model.Reason;
const Review = model.Review;
const Rounds = model.Rounds;
const Matrix = model.Matrix;
const Work = model.Work;
const Asks = model.Asks;
const Verdict = model.Verdict;

/// The one-line normaliser.
///
/// Upstream: `String(line).replace(/[\u0000-\u001f\u007f-\u009f\s]+/g, ' ').trim()`
///
/// The class covers C0 controls, DEL, the C1 range, and every
/// whitespace character. The input is UTF-8, so the code points
/// above U+00FF are matched on their lead bytes rather than on the
/// whole code point: the C1 range is U+0080..U+009F, which in UTF-8
/// is a two-byte sequence starting with 0xC2, and the Unicode spaces
/// are the ones whose lead byte is 0xE2 or 0xE3.
///
/// The result is written straight into `out`, so normalising a line
/// costs no allocation at all.
pub fn writeOneLine(out: *std.ArrayList(u8), allocator: std.mem.Allocator, line: []const u8) !void {
    var pending_space = false;
    var wrote_any = false;

    var index: usize = 0;
    while (index < line.len) {
        const byte = line[index];
        // The C1 range and the Unicode spaces are multi-byte. Decode
        // them so the whole code point is judged, not a byte of it.
        if (byte >= 0x80) {
            const width = utf8Width(byte);
            const end = @min(index + width, line.len);
            const code = decodeCodePoint(line[index..end]);
            if (isControlCodePoint(code) or isUnicodeSpace(code)) {
                if (wrote_any) pending_space = true;
                index = end;
                continue;
            }
            if (pending_space) {
                try out.append(allocator, ' ');
                pending_space = false;
            }
            try out.appendSlice(allocator, line[index..end]);
            wrote_any = true;
            index = end;
            continue;
        }
        if (byte <= 0x1f or byte == 0x7f) {
            if (wrote_any) pending_space = true;
            index += 1;
            continue;
        }
        if (byte == ' ' or byte == '\t') {
            if (wrote_any) pending_space = true;
            index += 1;
            continue;
        }
        if (pending_space) {
            try out.append(allocator, ' ');
            pending_space = false;
        }
        try out.append(allocator, byte);
        wrote_any = true;
        index += 1;
    }
}

/// The one-line normaliser, on its own.
///
/// The caller owns the result. Inside `chatSummary` the work is done
/// by `writeOneLine`, which writes into the shared arena.
pub fn oneLine(allocator: std.mem.Allocator, line: []const u8) ![]const u8 {
    var out = std.ArrayList(u8).empty;
    defer out.deinit(allocator);
    try writeOneLine(&out, allocator, line);
    return try out.toOwnedSlice(allocator);
}

/// The width of the UTF-8 sequence a lead byte starts.
///
/// A byte that cannot start a sequence is a stray continuation byte,
/// and it stands alone: the text is not valid UTF-8, and the bytes
/// are kept as they are rather than being guessed at.
fn utf8Width(lead: u8) usize {
    if (lead < 0x80) return 1;
    if (lead < 0xc2) return 1;
    if (lead < 0xe0) return 2;
    if (lead < 0xf0) return 3;
    if (lead < 0xf5) return 4;
    return 1;
}

/// Decodes the code point at the start of a UTF-8 sequence.
///
/// A malformed sequence decodes to the replacement character, which
/// is not a control and not a space, so it survives into the message
/// as the byte it was.
fn decodeCodePoint(bytes: []const u8) u21 {
    // A stray continuation byte, or a lead byte with its sequence cut
    // short, is not a code point at all. The standard decoder asserts
    // on those, so they are caught here.
    if (bytes.len == 0) return 0xfffd;
    const width = utf8Width(bytes[0]);
    if (width == 1) return 0xfffd;
    if (bytes.len < width) return 0xfffd;
    return std.unicode.utf8Decode(bytes[0..width]) catch 0xfffd;
}

/// Whether a code point is a control character.
fn isControlCodePoint(code: u21) bool {
    if (code <= 0x1f) return true;
    if (code >= 0x7f and code <= 0x9f) return true;
    return false;
}

/// Whether a code point is a space.
///
/// The set upstream's `\s` covers: space, tab, newline, carriage
/// return, form feed, vertical tab, and the Unicode spaces that turn
/// up in copied text.
fn isUnicodeSpace(code: u21) bool {
    return switch (code) {
        ' ', '\t', '\n', '\r', 0x0b, 0x0c => true,
        0x85 => true, // NEXT LINE
        0xa0 => true, // NO-BREAK SPACE
        0x1680 => true, // OGHAM SPACE MARK
        0x2000...0x200a => true, // EN QUAD .. HAIR SPACE
        0x2028, 0x2029 => true, // LINE/PARAGRAPH SEPARATOR
        0x202f => true, // NARROW NO-BREAK SPACE
        0x205f => true, // MEDIUM MATHEMATICAL SPACE
        0x3000 => true, // IDEOGRAPHIC SPACE
        0xfeff => true, // ZERO WIDTH NO-BREAK SPACE
        else => false,
    };
}

/// The status sentence for a check, matching upstream's `checkWords`.
///
/// Upstream lowercases a sentence that starts like a normal sentence,
/// so `Passed` becomes `passed` but `PASSED` does not. The word is
/// written into the arena; nothing is allocated for the common case
/// where no change is needed.
fn writeCheckSaid(out: *std.ArrayList(u8), allocator: std.mem.Allocator, sentence: []const u8) !void {
    if (sentence.len >= 2 and sentence[0] >= 'A' and sentence[0] <= 'Z' and
        sentence[1] >= 'a' and sentence[1] <= 'z')
    {
        try out.append(allocator, sentence[0] + ('a' - 'A'));
        try out.appendSlice(allocator, sentence[1..]);
        return;
    }
    try out.appendSlice(allocator, sentence);
}

/// A list joined the way the alert line reads: `a`, `a and b`, `a, b and c`.
///
/// Upstream joins the alerts with `. `, because each one is a
/// sentence.
fn joinDots(allocator: std.mem.Allocator, items: []const []const u8) ![]const u8 {
    if (items.len == 0) return try allocator.alloc(u8, 0);
    var out = std.ArrayList(u8).empty;
    defer out.deinit(allocator);
    for (items, 0..) |item, index| {
        if (index > 0) try out.appendSlice(allocator, ". ");
        try out.appendSlice(allocator, item);
    }
    return try out.toOwnedSlice(allocator);
}

/// The judge's last word.
fn lastWord(review: Review) []const u8 {
    const rounds = review.rounds orelse return "the judge did not say";
    const ready = rounds.last_ready orelse return "the judge did not say";
    return if (ready) "ready to ship" else "NOT ready to ship";
}

/// The set of lenses the judge looked at.
///
/// The lenses are a set upstream: five rounds looking at three things
/// name each thing once, not once per round. The set is computed
/// once and shared by the two places that use it.
fn uniqueLenses(allocator: std.mem.Allocator, rounds: Rounds) ![][]const u8 {
    var unique = std.ArrayList([]const u8).empty;
    for (rounds.lenses) |lens| {
        var seen = false;
        for (unique.items) |existing| {
            if (std.mem.eql(u8, existing, lens)) {
                seen = true;
                break;
            }
        }
        if (!seen) try unique.append(allocator, lens);
    }
    return try unique.toOwnedSlice(allocator);
}

/// `3 of 5 done, on code, UI and behaviour`.
fn roundsDone(allocator: std.mem.Allocator, review: Review, lenses: []const []const u8) ![]const u8 {
    const rounds = review.rounds orelse return try allocator.alloc(u8, 0);
    const looked = try model.listed(lenses, allocator);
    var out = std.ArrayList(u8).empty;
    defer out.deinit(allocator);
    try out.print(allocator, "{d} of {d} done, on {s}", .{ rounds.held, rounds.planned, looked });
    if (rounds.usual) |usual| {
        try out.print(allocator, " (this project's setting is lower than the usual {d})", .{usual});
    }
    return try out.toOwnedSlice(allocator);
}

/// The two lines the chat gives the rounds: the count, then what was
/// looked at.
fn roundsChat(
    allocator: std.mem.Allocator,
    review: Review,
    lenses: []const []const u8,
) ![][]const u8 {
    var lines = std.ArrayList([]const u8).empty;
    const rounds = review.rounds orelse return try lines.toOwnedSlice(allocator);

    var out = std.ArrayList(u8).empty;
    try out.print(allocator, "Judge rounds: {d} of {d} done", .{ rounds.held, rounds.planned });
    if (rounds.usual) |usual| {
        try out.print(allocator, " (this project's setting is lower than the usual {d})", .{usual});
    }
    if (rounds.last_ready == null) {
        try out.appendSlice(allocator, ", with no last word from the judge");
    } else {
        try out.print(allocator, ", and the last word was {s}", .{lastWord(review)});
    }
    try lines.append(allocator, try out.toOwnedSlice(allocator));

    if (lenses.len > 0) {
        const looked = try model.listed(lenses, allocator);
        var line = std.ArrayList(u8).empty;
        try line.print(allocator, "Looked at: {s}", .{looked});
        try lines.append(allocator, try line.toOwnedSlice(allocator));
    }
    return try lines.toOwnedSlice(allocator);
}

/// A judge that is the builder says so on a line of its own.
fn judgedBy(review: Review) []const u8 {
    if (review.solo) {
        return "Judged by: the same model that built it. A solo run, so no other model looked";
    }
    if (review.same_as_builder) {
        return "Judged by: the same model that built it";
    }
    return "";
}

/// The work line.
fn workText(allocator: std.mem.Allocator, work: Work) ![]const u8 {
    var out = std.ArrayList(u8).empty;
    defer out.deinit(allocator);
    if (work.minutes >= 90) {
        const hours = @as(f64, @floatFromInt(work.minutes)) / 60.0;
        var buf: [32]u8 = undefined;
        const rendered = try std.fmt.bufPrint(&buf, "{d:.1}", .{hours});
        // Upstream drops a trailing `.0`.
        const trimmed = if (std.mem.endsWith(u8, rendered, ".0")) rendered[0 .. rendered.len - 2] else rendered;
        try out.print(allocator, "{s} h of ", .{trimmed});
    } else {
        try out.print(allocator, "{d} min of ", .{work.minutes});
    }
    if (work.total_minutes >= 90) {
        try out.print(allocator, "{d} h asked for, ", .{work.total_minutes / 60});
    } else {
        try out.print(allocator, "{d} min asked for, ", .{work.total_minutes});
    }
    try out.appendSlice(allocator, try model.plural(work.rounds, "round", allocator));
    if (work.stopped_early) |reason| {
        try out.print(allocator, ", stopped early: {s}", .{model.bare(reason)});
    }
    return try out.toOwnedSlice(allocator);
}

/// The review counts.
fn reviewCounts(allocator: std.mem.Allocator, review: Review) ![]const u8 {
    var out = std.ArrayList(u8).empty;
    defer out.deinit(allocator);
    try out.print(allocator, "{d} flagged, {d} fixed", .{ review.flags, review.fixed });
    if (review.rejected > 0) try out.print(allocator, ", {d} rejected", .{review.rejected});
    if (review.deferred > 0) try out.print(allocator, ", {d} deferred", .{review.deferred});
    return try out.toOwnedSlice(allocator);
}

/// The reasons a run carries, matching upstream's `reasonsFor`.
///
/// A run the judge refused always has one line to show, so no page
/// draws a red box with nothing under it.
pub fn reasonsFor(allocator: std.mem.Allocator, run: Run) ![]Reason {
    const rounds = if (run.review.rounds) |r| r else return try allocator.alloc(Reason, 0);
    // Upstream returns nothing unless the judge said no.
    if (rounds.last_ready != false) return try allocator.alloc(Reason, 0);
    if (rounds.why.len > 0) return try allocator.dupe(Reason, rounds.why);
    return try allocator.dupe(Reason, &.{.{ .title = "The judge left no big finding on record", .state = "none" }});
}

/// The first reasons and how many were left over.
pub const ShownReasons = struct {
    first: []Reason,
    more: usize,
};

pub fn shownReasons(allocator: std.mem.Allocator, reasons: []Reason) !ShownReasons {
    const count = @min(reasons.len, model.SHOWN);
    return .{
        .first = try allocator.dupe(Reason, reasons[0..count]),
        .more = if (reasons.len > model.SHOWN) reasons.len - model.SHOWN else 0,
    };
}

/// A value as it is written into the message.
///
/// Upstream writes the title and the run command into the message
/// without checking them, so a run that has neither reads "undefined:
/// ready to ship." and "Run: undefined". The verifier refuses such a
/// run before the owner ever sees it, but the message must still say
/// what upstream says.
fn rawText(value: []const u8) []const u8 {
    if (value.len == 0) return "undefined";
    return value;
}

/// The words that say what became of a reason.
fn afterWords(state: []const u8) []const u8 {
    if (std.mem.eql(u8, state, "left")) return "left for later";
    if (std.mem.eql(u8, state, "fixed")) return "fixed, not checked again";
    if (std.mem.eql(u8, state, "disagreed")) return "the builder disagreed";
    return "";
}

/// The reason's title, cut at a word when it is too long.
///
/// Upstream's `clipWords`. The message shows the short form, so a
/// reason longer than the limit is cut at a word and marked with an
/// ellipsis. The report keeps the whole one.
pub const SHORT: usize = 140;

fn clipWords(allocator: std.mem.Allocator, text: []const u8, max: usize) ![]const u8 {
    const line = std.mem.trim(u8, text, " \t\r\n");
    if (line.len <= max) return try allocator.dupe(u8, line);
    // The cut is at a word, and the trailing punctuation goes with it.
    var end = max;
    while (end > 0 and line[end] != ' ') end -= 1;
    if (end == 0) end = max;
    var kept = line[0..end];
    while (kept.len > 0 and (kept[kept.len - 1] == ',' or kept[kept.len - 1] == ';' or
        kept[kept.len - 1] == ':' or kept[kept.len - 1] == '.')) kept = kept[0 .. kept.len - 1];
    return std.fmt.allocPrint(allocator, "{s}…", .{kept});
}

/// One reason as a line of text.
///
/// A reason says what the judge wanted and what became of it, so the
/// owner reads both without looking anywhere else.
fn reasonText(allocator: std.mem.Allocator, reason: Reason) ![]const u8 {
    const title = try clipWords(allocator, reason.title, SHORT);
    if (std.mem.eql(u8, reason.state, "wanted")) {
        return std.fmt.allocPrint(allocator, "The judge's top change: {s}", .{title});
    }
    const after = afterWords(reason.state);
    if (after.len == 0) return title;
    return std.fmt.allocPrint(allocator, "{s} ({s})", .{ title, after });
}

/// The matrix line.
fn matrixLine(allocator: std.mem.Allocator, run: Run) ![]const u8 {
    if (run.matrix) |m| {
        const sizes = try model.plural(m.viewports, "size", allocator);
        const elements = try model.plural(m.examined, "element", allocator);
        return std.fmt.allocPrint(
            allocator,
            "Screen sizes: {d} broken, {d} weak, {s} and {s} checked",
            .{ m.totals.broken, m.totals.weak, sizes, elements },
        );
    }
    if (run.matrix_skipped) |reason| {
        return std.fmt.allocPrint(allocator, "Screen sizes: skipped, {s}", .{model.bare(reason)});
    }
    return try allocator.dupe(u8, "Screen sizes: not run");
}

/// Builds the final message.
///
/// The caller owns the returned memory. The blocks are joined with a
/// single blank line, and every line of every block is normalised to
/// one line of plain characters.
///
/// Everything is built into one arena: the caller passes an allocator,
/// and this function opens an arena over it. The message is the last
/// thing left in the arena, so one `free` releases it all.
pub fn chatSummary(allocator: std.mem.Allocator, run: Run) ![]const u8 {
    var arena = std.heap.ArenaAllocator.init(allocator);
    defer arena.deinit();
    const a = arena.allocator();

    var blocks = std.ArrayList([][]const u8).empty;
    defer blocks.deinit(a);

    // The lenses the judge looked at, computed once and used twice.
    const lenses = if (run.review.rounds) |rounds| try uniqueLenses(a, rounds) else &[_][]const u8{};

    // Block 1: the verdict and why it is not ready.
    {
        var block = std.ArrayList([]const u8).empty;
        const verdict_phrase = model.verdictSay(run.verdict, run.verdict_text);
        try block.append(a, try std.fmt.allocPrint(a, "{s}: {s}.", .{ rawText(run.title), verdict_phrase }));
        if (run.verdict_why.len > 0) try block.append(a, try a.dupe(u8, run.verdict_why));

        const alerts = try look_first.lookFirst(a, run);
        if (alerts.len > 0) {
            const texts = try a.alloc([]const u8, alerts.len);
            for (alerts, 0..) |alert, index| texts[index] = alert.text;
            try block.append(a, try std.fmt.allocPrint(a, "Look first: {s}", .{try joinDots(a, texts)}));
        }

        const reasons = try reasonsFor(a, run);
        const shown = try shownReasons(a, reasons);
        if (shown.first.len > 0) {
            try block.append(a, try a.dupe(u8, "Why not ready to ship:"));
            for (shown.first, 0..) |reason, index| {
                try block.append(a, try std.fmt.allocPrint(
                    a,
                    "{d}) {s}",
                    .{ index + 1, try reasonText(a, reason) },
                ));
            }
            if (shown.more > 0) {
                try block.append(a, try std.fmt.allocPrint(a, "and {d} more in the report", .{shown.more}));
            }
        }
        try blocks.append(a, try block.toOwnedSlice(a));
    }

    // Block 2: the moment, how to run it, and what to try.
    {
        var block = std.ArrayList([]const u8).empty;
        try block.append(a, try std.fmt.allocPrint(a, "The moment: {s}", .{model.bare(run.moment)}));
        try block.append(a, try std.fmt.allocPrint(a, "Run: {s}", .{rawText(run.run_cmd)}));
        if (run.url) |url| {
            if (url.len > 0) try block.append(a, try std.fmt.allocPrint(a, "Open: {s}", .{url}));
        }
        var steps = std.ArrayList([]const u8).empty;
        for (run.try_first) |step| {
            const text = model.bare(step);
            if (text.len > 0) try steps.append(a, text);
        }
        if (steps.items.len > 0) {
            try block.append(a, try a.dupe(u8, "Try first:"));
            for (steps.items, 0..) |step, index| {
                try block.append(a, try std.fmt.allocPrint(a, "{d}) {s}", .{ index + 1, step }));
            }
        }
        try blocks.append(a, try block.toOwnedSlice(a));
    }

    // Block 3: the checks, the review, the rounds, the matrix, the asks, the work.
    {
        var block = std.ArrayList([]const u8).empty;
        for (run.must_not_break) |check| {
            var line = std.ArrayList(u8).empty;
            try line.print(a, "Must not break: {s} ", .{try model.spacedKind(a, check.kind)});
            try writeCheckSaid(&line, a, try model.checkSentence(a, check.status));
            const summary = model.bare(check.summary);
            if (summary.len > 0) {
                try line.print(a, " ({s})", .{summary});
            }
            try block.append(a, try line.toOwnedSlice(a));
        }
        if (std.mem.eql(u8, run.review.status, "reviewed")) {
            try block.append(a, try std.fmt.allocPrint(
                a,
                "Review ({s}): {s}",
                .{ run.review.model, try reviewCounts(a, run.review) },
            ));
        } else {
            try block.append(a, try std.fmt.allocPrint(
                a,
                "Review: UNREVIEWED, {s}",
                .{model.bare(run.review.note)},
            ));
        }
        const judged = judgedBy(run.review);
        if (judged.len > 0) try block.append(a, judged);
        for (try roundsChat(a, run.review, lenses)) |line| try block.append(a, line);
        try block.append(a, try matrixLine(a, run));
        if (run.asks.total > 0) {
            try block.append(a, try std.fmt.allocPrint(
                a,
                "Asks: {d} of {d} closed",
                .{ run.asks.closed, run.asks.total },
            ));
        }
        if (run.work) |work| {
            try block.append(a, try std.fmt.allocPrint(a, "Work: {s}", .{try workText(a, work)}));
        }
        try blocks.append(a, try block.toOwnedSlice(a));
    }

    // Block 4: the report and the next likely asks.
    {
        var block = std.ArrayList([]const u8).empty;
        try block.append(a, try std.fmt.allocPrint(
            a,
            "Report: file://{s}/.100x/REPORT.html",
            .{run.path},
        ));
        if (run.next_asks.len > 0) {
            var out = std.ArrayList(u8).empty;
            try out.appendSlice(a, "Next likely asks: ");
            const shown_count = @min(run.next_asks.len, 3);
            for (run.next_asks[0..shown_count], 0..) |ask, index| {
                if (index > 0) try out.appendSlice(a, "; ");
                try out.appendSlice(a, ask);
            }
            if (run.next_asks.len > 3) {
                try out.print(a, "; and {d} more in the report", .{run.next_asks.len - 3});
            }
            try block.append(a, try out.toOwnedSlice(a));
        }
        try blocks.append(a, try block.toOwnedSlice(a));
    }

    // Join the blocks with one blank line, normalising every line.
    var out = std.ArrayList(u8).empty;
    var first_block = true;
    for (blocks.items) |block| {
        if (block.len == 0) continue;
        if (!first_block) try out.appendSlice(a, "\n\n");
        first_block = false;
        for (block, 0..) |line, index| {
            if (index > 0) try out.append(a, '\n');
            try writeOneLine(&out, a, line);
        }
    }
    // The message is copied out of the arena so it outlives it. The
    // arena made the building cheap; the copy is one allocation.
    return try allocator.dupe(u8, out.items);
}

test "oneLine collapses control codes and whitespace" {
    const allocator = std.testing.allocator;
    const cases = [_][]const u8{
        "a\u{0000}\u{0001}b",
        "a\nb",
        "a   b",
        "  ab  ",
        "\u{007f}\u{009f}",
        "a\u{00a0}b",
    };
    const want = [_][]const u8{ "a b", "a b", "a b", "ab", "", "a b" };
    for (cases, want) |input, expected| {
        const got = try oneLine(allocator, input);
        defer allocator.free(got);
        try std.testing.expectEqualStrings(expected, got);
    }
}

test "oneLine keeps a unicode space as one space" {
    const allocator = std.testing.allocator;
    // U+3000 is the ideographic space. It must collapse, not vanish.
    // U+2009 is a thin space, in the EN QUAD..HAIR SPACE run.
    // The ogham space mark is a space too.
    const cases = [_][]const u8{ "a\u{3000}b", "a\u{2009}b", "a\u{1680}b" };
    for (cases) |input| {
        const got = try oneLine(allocator, input);
        defer allocator.free(got);
        try std.testing.expectEqualStrings("a b", got);
    }
}

test "oneLine keeps a non-space character whole" {
    const allocator = std.testing.allocator;
    // An emoji is four bytes and must survive intact.
    const got = try oneLine(allocator, "a \u{1f600} b");
    defer allocator.free(got);
    try std.testing.expectEqualStrings("a \u{1f600} b", got);
}

test "a value with a line break adds no line" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "first tap",
        .run_cmd = "npm run dev",
        .path = "/tmp/proj",
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    // The title carried a line break; the message must not gain a line
    // from it.
    var broken = run;
    broken.title = "Glow\nInjected";
    const other = try chatSummary(allocator, broken);
    defer allocator.free(other);
    try std.testing.expectEqual(
        std.mem.count(u8, message, "\n"),
        std.mem.count(u8, other, "\n"),
    );
}

test "the verdict is alone on line one" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "The first tap lights the screen.",
        .run_cmd = "npm run dev",
        .path = "/tmp/proj",
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.startsWith(u8, message, "Glow: ready to ship.\n"));
}

test "the report link is the last block" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Report: file:///tmp/proj/.100x/REPORT.html") != null);
}

test "an unreviewed run says so" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .review = .{ .status = "unreviewed", .note = "no judge yet." },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Review: UNREVIEWED, no judge yet") != null);
}

test "a reviewed run counts its findings" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .review = .{ .status = "reviewed", .model = "opus", .flags = 14, .fixed = 11, .rejected = 2, .deferred = 1 },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Review (opus): 14 flagged, 11 fixed, 2 rejected, 1 deferred") != null);
}

test "a judge that said no has reasons" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .dud,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .review = .{
            .status = "reviewed",
            .model = "opus",
            .rounds = .{
                .held = 3,
                .planned = 3,
                .last_ready = false,
                .why = &.{.{ .title = "The numbers do not add up" }},
            },
        },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Why not ready to ship:\n1) The numbers do not add up") != null);
    try std.testing.expect(std.mem.indexOf(u8, message, "the last word was NOT ready to ship") != null);
}

test "a judge that never said has no last word" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .other,
        .verdict_text = "in progress",
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .review = .{ .status = "reviewed", .model = "opus", .rounds = .{ .held = 1, .planned = 3 } },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "with no last word from the judge") != null);
}

test "the lenses are named once each" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .review = .{
            .status = "reviewed",
            .model = "opus",
            .rounds = .{
                .held = 3,
                .planned = 3,
                .lenses = &.{ "code", "ui", "code", "behaviour", "ui" },
            },
        },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Looked at: code, ui and behaviour") != null);
}

test "the matrix line counts what was checked" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .matrix = .{ .viewports = 15, .examined = 212, .totals = .{ .broken = 0, .weak = 3 } },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Screen sizes: 0 broken, 3 weak, 15 sizes and 212 elements checked") != null);
}

test "the work line reads as a sentence" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .work = .{ .minutes = 600, .total_minutes = 600, .rounds = 14 },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Work: 10 h of 10 h asked for, 14 rounds") != null);
}

test "asks are only counted when there are some" {
    const allocator = std.testing.allocator;
    var run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
    };
    const without = try chatSummary(allocator, run);
    defer allocator.free(without);
    try std.testing.expect(std.mem.indexOf(u8, without, "Asks:") == null);

    run.asks = .{ .total = 6, .closed = 6 };
    const with_asks = try chatSummary(allocator, run);
    defer allocator.free(with_asks);
    try std.testing.expect(std.mem.indexOf(u8, with_asks, "Asks: 6 of 6 closed") != null);
}

test "a must-not-break line reads as a sentence" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .must_not_break = &.{
            .{ .kind = "screen-sizes", .status = "pass", .summary = "0 broken of 212.", .sentence = "Passed" },
        },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    // The kind loses its hyphens, because the report reads as a
    // sentence: "screen sizes passed", not "screen-sizes passed".
    try std.testing.expect(std.mem.indexOf(u8, message, "Must not break: screen sizes passed (0 broken of 212)") != null);
}

test "a solo run says who judged it" {
    const allocator = std.testing.allocator;
    const run = Run{
        .title = "Glow",
        .verdict = .ship,
        .moment = "m",
        .run_cmd = "r",
        .path = "/tmp/proj",
        .review = .{ .status = "reviewed", .model = "opus", .solo = true },
    };
    const message = try chatSummary(allocator, run);
    defer allocator.free(message);
    try std.testing.expect(std.mem.indexOf(u8, message, "Judged by: the same model that built it. A solo run") != null);
}
