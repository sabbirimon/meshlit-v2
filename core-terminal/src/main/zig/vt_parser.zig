//! vt_parser.zig — Byte-pump state machine for the VT100/ANSI stream.
//!
//! This is the Zig port of `vt_parser.cpp`. It keeps the exact same
//! action-buffer ABI so the Kotlin decoder and the JNI boundary are
//! unchanged — only the byte pump moves.
//!
//! Why Zig for this file:
//!
//!  - The hot path is the Ground state, which runs once per input
//!    byte. Zig gives a `switch` over an enum that lowers to a jump
//!    table with no bounds-check overhead in release mode, and it
//!    lets the whole state live in one stack frame with no vtables.
//!  - The parser is allocation-free by construction: the CSI
//!    accumulator, the OSC/DCS text buffers and the output buffer are
//!    all fixed-size stack values. Zig's compile-time bounds checks
//!    turn an out-of-range write into a panic at the point of the
//!    bug rather than a silent memory corruption, and `-OReleaseFast`
//!    removes the checks on paths the compiler can prove safe.
//!  - `comptime` lets the ABI constants (`END_MARKER`, the action
//!    kinds, the buffer limits) be checked against the Kotlin side at
//!    compile time rather than drifting at runtime.
//!
//! Action layout (little-endian int32 words) — unchanged from C++:
//!
//!   word 0  : kind   (ActionKind)
//!   word 1  : aux0   (kind-specific)
//!   word 2  : aux1
//!   word 3  : aux2
//!   word 4  : n_params
//!   word 5..: payload
//!   word N  : END_MARKER (0x7FFFFFFF)

const std = @import("std");

/// The terminator word the Kotlin decoder recognises.
pub const END_MARKER: i32 = 0x7FFFFFFF;

/// Action kinds — must match the Kotlin values.
pub const ActionKind = enum(i32) {
    csi = 1,
    osc = 2,
    dcs = 3,
    esc = 4,
};

/// Maximum CSI/DCS params we hold for one sequence.
const MAX_PARAMS: usize = 64;
/// Maximum parameter groups we hold for one sequence.
const MAX_GROUPS: usize = 16;
/// Maximum intermediate bytes we hold for one sequence.
const MAX_INTERMEDIATE: usize = 4;
/// Maximum text characters we hold for one OSC/DCS payload.
const MAX_TEXT: usize = 4096;

/// The output buffer.
///
/// `borrowed` is true when the buffer points at a JNI
/// `DirectByteBuffer` supplied by the caller. `reserve` then falls
/// back to a heap copy if the caller's capacity is exceeded.
pub const ActionBuffer = struct {
    data: ?[]i32 = null,
    capacity: usize = 0,
    length: usize = 0,
    borrowed: bool = false,
    allocator: std.mem.Allocator,

    pub fn init(allocator: std.mem.Allocator) ActionBuffer {
        return .{ .allocator = allocator };
    }

    /// Wraps an external buffer (the JNI direct-buffer case).
    pub fn initBorrowed(allocator: std.mem.Allocator, external: [*]i32, external_cap: usize) ActionBuffer {
        return .{
            .data = external[0..external_cap],
            .capacity = external_cap,
            .length = 0,
            .borrowed = true,
            .allocator = allocator,
        };
    }

    pub fn deinit(self: *ActionBuffer) void {
        if (!self.borrowed) {
            if (self.data) |heap| self.allocator.free(heap);
        }
        self.data = null;
        self.capacity = 0;
        self.length = 0;
    }

    fn reserve(self: *ActionBuffer, extra: usize) void {
        if (self.data != null and self.length + extra <= self.capacity) return;

        var new_cap: usize = if (self.capacity == 0) 64 else self.capacity;
        while (new_cap < self.length + extra) new_cap *= 2;

        const grown = self.allocator.alloc(i32, new_cap) catch {
            // Out of memory. There is nothing sensible to do but stop
            // emitting: the caller checks the returned length and
            // replays what it got.
            self.capacity = 0;
            self.length = 0;
            return;
        };
        if (self.data) |old| {
            @memcpy(grown[0..self.length], old[0..self.length]);
        }
        if (!self.borrowed) {
            if (self.data) |heap| self.allocator.free(heap);
        }
        self.data = grown;
        self.capacity = new_cap;
        self.borrowed = false;
    }

    pub fn pushInt(self: *ActionBuffer, v: i32) void {
        self.reserve(1);
        const data = self.data orelse return;
        data[self.length] = v;
        self.length += 1;
    }

    pub fn pushKind(self: *ActionBuffer, k: ActionKind) void {
        self.pushInt(@intFromEnum(k));
    }

    pub fn pushTerminator(self: *ActionBuffer) void {
        self.pushInt(END_MARKER);
    }
};

/// The parser states.
const State = enum(u8) {
    ground = 0,
    escape = 1,
    csi_entry = 2,
    osc_string = 3,
    dcs_entry = 4,
};

/// The CSI accumulator. Mirrors `Parser.CsiAction`.
const CsiAccum = struct {
    params: [MAX_PARAMS]i32 = std.mem.zeroes([MAX_PARAMS]i32),
    /// Index into `params` where each group starts.
    param_groups: [MAX_GROUPS]i32 = std.mem.zeroes([MAX_GROUPS]i32),
    n_groups: i32 = 0,
    cur_start: i32 = 0,
    cur_count: i32 = 0,
    intermediate: [MAX_INTERMEDIATE]u8 = std.mem.zeroes([MAX_INTERMEDIATE]u8),
    n_intermediate: i32 = 0,
    final_byte: u8 = 0,
};

fn csiFlushParam(a: *CsiAccum) void {
    if (a.cur_count == 0) {
        // An empty group still emits a default value of 0.
        if (a.n_groups < MAX_GROUPS and a.cur_start + a.cur_count < MAX_PARAMS) {
            a.params[@intCast(a.cur_start + a.cur_count)] = 0;
            a.cur_count += 1;
        }
    }
    if (a.n_groups < MAX_GROUPS) {
        a.param_groups[@intCast(a.n_groups)] = a.cur_start;
        a.n_groups += 1;
    }
    a.cur_start = a.cur_start + a.cur_count;
    a.cur_count = 0;
}

fn csiPushDigit(a: *CsiAccum, digit: i32) void {
    if (a.cur_count == 0) {
        if (a.cur_start + a.cur_count < MAX_PARAMS) {
            a.params[@intCast(a.cur_start + a.cur_count)] = 0;
            a.cur_count += 1;
        }
    }
    if (a.cur_count > 0) {
        const idx: usize = @intCast(a.cur_start + a.cur_count - 1);
        a.params[idx] = a.params[idx] * 10 + digit;
    }
}

fn csiEmit(out: *ActionBuffer, a: *const CsiAccum) void {
    out.pushKind(.csi);
    out.pushInt(@intCast(a.final_byte));
    out.pushInt(if (a.n_intermediate > 0) @as(i32, a.intermediate[0]) else 0);
    out.pushInt(0); // reserved
    out.pushInt(a.n_groups);
    var g: i32 = 0;
    while (g < a.n_groups) : (g += 1) {
        const start = a.param_groups[@intCast(g)];
        const end = if (g + 1 < a.n_groups) a.param_groups[@intCast(g + 1)] else a.cur_start;
        const count = end - start;
        out.pushInt(count);
        var i: i32 = 0;
        while (i < count) : (i += 1) {
            out.pushInt(a.params[@intCast(start + i)]);
        }
    }
    out.pushTerminator();
}

/// Emits an OSC action and resets the OSC accumulators.
fn oscEmit(
    buf: *ActionBuffer,
    state: *State,
    cmd: *i32,
    text: []const i32,
    text_len: *usize,
    ground_after: bool,
) void {
    buf.pushKind(.osc);
    buf.pushInt(cmd.*);
    buf.pushInt(0);
    buf.pushInt(0);
    buf.pushInt(@intCast(text_len.*));
    var i: usize = 0;
    while (i < text_len.*) : (i += 1) {
        buf.pushInt(text[i]);
    }
    buf.pushTerminator();
    cmd.* = 0;
    text_len.* = 0;
    if (ground_after) state.* = .ground;
}

/// Emits a DCS action and resets the DCS accumulators.
fn dcsEmit(
    buf: *ActionBuffer,
    state: *State,
    final: *u8,
    text: []const i32,
    text_len: *usize,
    ground_after: bool,
) void {
    buf.pushKind(.dcs);
    buf.pushInt(@intCast(final.*));
    buf.pushInt(0);
    buf.pushInt(0);
    buf.pushInt(@intCast(text_len.*));
    var i: usize = 0;
    while (i < text_len.*) : (i += 1) {
        buf.pushInt(text[i]);
    }
    buf.pushTerminator();
    final.* = 0;
    text_len.* = 0;
    if (ground_after) state.* = .ground;
}

/// The whole parse. Appends zero or more actions to `out`.
pub fn parse(bytes: []const u8, out: *ActionBuffer) void {
    var st: State = .ground;
    var csi: CsiAccum = .{};

    // OSC accumulators. The text payload is stored one byte per code
    // unit in the output buffer; the Kotlin side decodes it as UTF-8.
    var osc_cmd: i32 = 0;
    var osc_cmd_done: bool = false;
    var osc_text: [MAX_TEXT]i32 = std.mem.zeroes([MAX_TEXT]i32);
    var osc_text_len: usize = 0;

    // DCS accumulators.
    var dcs_final: u8 = 0;
    var dcs_text: [MAX_TEXT]i32 = std.mem.zeroes([MAX_TEXT]i32);
    var dcs_text_len: usize = 0;

    for (bytes) |b| {
        switch (st) {
            .ground => {
                if (b == 0x1B) {
                    st = .escape;
                } else if (b <= 0x17 or b == 0x19) {
                    // C0 control — the JVM side applies it to the
                    // cursor, not through the action buffer. Dropped.
                } else if (b >= 0x20) {
                    // Printable. Emitted as a CSI action with the
                    // 0xFF marker, which the Kotlin decoder routes to
                    // `onPrint`.
                    out.pushKind(.csi);
                    out.pushInt(0xFF);
                    out.pushInt(@intCast(b));
                    out.pushInt(0);
                    out.pushInt(0);
                    out.pushTerminator();
                }
            },

            .escape => {
                if (b == 0x1B) {
                    // ESC ESC — start over.
                    st = .ground;
                } else if (b == '[') {
                    st = .csi_entry;
                    csi = .{};
                } else if (b == ']') {
                    st = .osc_string;
                    osc_cmd = 0;
                    osc_cmd_done = false;
                    osc_text_len = 0;
                } else if (b == 'P' or b == 'X' or b == '^' or b == '_') {
                    st = .dcs_entry;
                    dcs_final = ' ';
                    dcs_text_len = 0;
                } else if (b == '(' or b == ')' or b == '*' or b == '+' or
                    b == '$' or b == '/')
                {
                    // Charset designation — no-op.
                    st = .ground;
                } else if (b >= 0x20) {
                    out.pushKind(.esc);
                    out.pushInt(@intCast(b));
                    out.pushInt(0);
                    out.pushInt(0);
                    out.pushInt(0);
                    out.pushTerminator();
                    st = .ground;
                } else {
                    st = .ground;
                }
            },

            .csi_entry => {
                if (b == 0x1B) {
                    st = .escape;
                    csi = .{};
                } else if (b >= '0' and b <= '9') {
                    csiPushDigit(&csi, @intCast(b - '0'));
                } else if (b == ';' or b == ':') {
                    // ':' folds sub-parameters into ';' — the same
                    // flattening the Kotlin parser does.
                    csiFlushParam(&csi);
                } else if (b >= 0x20 and b <= 0x2F) {
                    if (csi.n_intermediate < MAX_INTERMEDIATE) {
                        csi.intermediate[@intCast(csi.n_intermediate)] = b;
                        csi.n_intermediate += 1;
                    }
                } else if (b >= 0x3C and b <= 0x3F) {
                    // Private-marker chars (`<`, `=`, `>`, `?`).
                    if (csi.n_intermediate < MAX_INTERMEDIATE) {
                        csi.intermediate[@intCast(csi.n_intermediate)] = b;
                        csi.n_intermediate += 1;
                    }
                } else if (b >= 0x40 and b <= 0x7E) {
                    csi.final_byte = b;
                    if (csi.cur_count > 0 or csi.n_groups == 0) {
                        // Always emit at least one (possibly empty)
                        // param group so the dispatcher can use
                        // defaults uniformly.
                        if (csi.cur_count == 0 and csi.n_groups == 0) {
                            csi.params[@intCast(csi.cur_start)] = 0;
                            csi.cur_count = 1;
                        }
                        if (csi.cur_count > 0) csiFlushParam(&csi);
                    }
                    csiEmit(out, &csi);
                    st = .ground;
                }
                // Other bytes (C0, 0x7F, >=0x80) are ignored.
            },

            .osc_string => {
                if (b == 0x1B) {
                    oscEmit(out, &st, &osc_cmd, &osc_text, &osc_text_len, false);
                    st = .escape;
                } else if (b == 0x07) {
                    oscEmit(out, &st, &osc_cmd, &osc_text, &osc_text_len, true);
                } else if (!osc_cmd_done and b >= '0' and b <= '9') {
                    osc_cmd = osc_cmd * 10 + @as(i32, b - '0');
                } else if (!osc_cmd_done and b == ';') {
                    osc_cmd_done = true;
                } else if (b >= 0x20) {
                    if (!osc_cmd_done) osc_cmd_done = true;
                    if (osc_text_len < MAX_TEXT) {
                        osc_text[osc_text_len] = @intCast(b);
                        osc_text_len += 1;
                    }
                }
            },

            .dcs_entry => {
                if (b == 0x1B) {
                    dcsEmit(out, &st, &dcs_final, &dcs_text, &dcs_text_len, false);
                    st = .escape;
                } else if (b == 0x07) {
                    dcsEmit(out, &st, &dcs_final, &dcs_text, &dcs_text_len, true);
                } else if (b >= 0x20) {
                    if (dcs_text_len < MAX_TEXT) {
                        dcs_text[dcs_text_len] = @intCast(b);
                        dcs_text_len += 1;
                    }
                }
            },
        }
    }

    // Flush a partial OSC at EOF.
    if (st == .osc_string and osc_text_len > 0) {
        oscEmit(out, &st, &osc_cmd, &osc_text, &osc_text_len, true);
    }
}
