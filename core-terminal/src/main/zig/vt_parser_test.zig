//! Tests for the Zig VT parser.
//!
//! The expectations are taken from the C++ implementation's behaviour
//! (which is itself pinned by the Kotlin decoder), so a drift between
//! the two native implementations shows up here rather than as a
//! mangled terminal screen at runtime.

const std = @import("std");
const testing = std.testing;
const parser = @import("vt_parser.zig");

/// The words the parser wrote, as a slice of the buffer.
fn words(buf: *parser.ActionBuffer) []const i32 {
    const data = buf.data orelse return &[_]i32{};
    return data[0..buf.length];
}

fn expectWords(expected: []const i32, buf: *parser.ActionBuffer) !void {
    const got = words(buf);
    try testing.expectEqual(expected.len, got.len);
    for (expected, got) |e, g| {
        try testing.expectEqual(e, g);
    }
}

test "a printable byte becomes a print marker action" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("A", &buf);

    try expectWords(&[_]i32{
        1, // CSI
        0xFF, // print marker
        'A', // the code point
        0,
        0,
        parser.END_MARKER,
    }, &buf);
}

test "a csi sequence carries its params" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b[1;31m", &buf);

    try expectWords(&[_]i32{
        1, // CSI
        'm', // final byte
        0, // no intermediate
        0, // reserved
        2, // two param groups
        1, // group one size
        1, // group one value
        1, // group two size
        31, // group two value
        parser.END_MARKER,
    }, &buf);
}

test "a csi sequence with no params still emits one group" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b[m", &buf);

    try expectWords(&[_]i32{
        1,
        'm',
        0,
        0,
        1, // one group
        1, // group size
        0, // the default value
        parser.END_MARKER,
    }, &buf);
}

test "a private marker byte becomes an intermediate" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b[?25h", &buf);

    try expectWords(&[_]i32{
        1,
        'h',
        '?', // the private marker
        0,
        1,
        1,
        25,
        parser.END_MARKER,
    }, &buf);
}

test "an esc final byte becomes an esc action" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b=", &buf);

    try expectWords(&[_]i32{
        4, // ESC
        '=',
        0,
        0,
        0,
        parser.END_MARKER,
    }, &buf);
}

test "an osc sequence carries its command and text" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b]0;title\x07", &buf);

    try expectWords(&[_]i32{
        2, // OSC
        0, // the command number
        0,
        0,
        5, // text length
        't',
        'i',
        't',
        'l',
        'e',
        parser.END_MARKER,
    }, &buf);
}

test "a dcs sequence carries its text" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1bPabc\x07", &buf);

    try expectWords(&[_]i32{
        3, // DCS
        ' ', // the default final byte
        0,
        0,
        3,
        'a',
        'b',
        'c',
        parser.END_MARKER,
    }, &buf);
}

test "a charset designation is dropped" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b(B", &buf);

    // The designation byte `(` is consumed and produces nothing. The
    // `B` that follows is a printable and is emitted normally, which
    // is what the C++ parser does too.
    try expectWords(&[_]i32{
        1,
        0xFF,
        'B',
        0,
        0,
        parser.END_MARKER,
    }, &buf);
}

test "a c0 control is dropped" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\n\x07\r", &buf);

    try expectWords(&[_]i32{}, &buf);
}

test "a partial osc at end of input is flushed" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("\x1b]0;abc", &buf);

    try expectWords(&[_]i32{
        2,
        0,
        0,
        0,
        3,
        'a',
        'b',
        'c',
        parser.END_MARKER,
    }, &buf);
}

test "several sequences in one buffer keep their order" {
    var buf = parser.ActionBuffer.init(testing.allocator);
    defer buf.deinit();

    parser.parse("A\x1b[1mB", &buf);

    try expectWords(&[_]i32{
        1,
        0xFF,
        'A',
        0,
        0,
        parser.END_MARKER,
        1,
        'm',
        0,
        0,
        1,
        1,
        1,
        parser.END_MARKER,
        1,
        0xFF,
        'B',
        0,
        0,
        parser.END_MARKER,
    }, &buf);
}

test "the buffer grows past a borrowed capacity without losing data" {
    // A borrowed buffer with room for one word only.
    var storage: [64]i32 = undefined;
    var buf = parser.ActionBuffer.initBorrowed(testing.allocator, &storage, 1);
    defer buf.deinit();

    parser.parse("\x1b[1;31m", &buf);

    // The parser grew into its own heap, so the returned length still
    // describes the full action.
    try testing.expect(buf.length > 1);
    try testing.expect(!buf.borrowed);
    const got = words(&buf);
    try testing.expectEqual(@as(i32, 1), got[0]);
    try testing.expectEqual(@as(i32, 'm'), got[1]);
}
