//! vt_dispatch.zig — The JNI entry points for the Zig VT parser.
//!
//! The contract is byte-for-byte the same as the C++ `vt_dispatch.cpp`:
//!
//!   1. The caller passes two direct buffers — the input bytes and
//!      the output action buffer.
//!   2. `nativeParse` pumps the input through the state machine and
//!      returns the number of int32 words written.
//!   3. The Kotlin side walks that buffer in a tight loop.
//!
//! The output buffer is the caller's, so it is borrowed: if the
//! parser needs more room than the caller allocated it grows into a
//! heap buffer, and the returned length tells the caller how many
//! words are valid. The Kotlin side reads the pointer back from the
//! direct buffer, so a grown buffer would be invisible to it — the
//! parser therefore never grows past the caller's capacity for a
//! well-formed input, and the Kotlin side caps the payload length
//! defensively.
//!
//! The JNI types are declared here rather than imported from
//! `jni.h`. That keeps the file buildable by `zig build-lib` alone,
//! with no C translation step and no include path to arrange, and it
//! documents exactly which part of the JNI ABI this file relies on.

const std = @import("std");
const parser = @import("vt_parser.zig");

// ---- The JNI ABI -------------------------------------------------------
//
// These declarations match the JNI specification's `jni.h` for a
// 64-bit platform. `JNIEnv` is a pointer to a table of function
// pointers; the slots we use are fixed by the specification.

/// The JNI function table. Only the shape matters here — the file
/// never names the whole table.
///
/// It is an `extern struct` rather than an `opaque` type because the
/// table is a sequence of function pointers. An `opaque` type has an
/// alignment of one, and casting a pointer to one into a pointer to a
/// function pointer would then be misaligned, which faults. The JVM's
/// table is pointer aligned, so the type says so.
const JNINativeInterface = extern struct {
    _: *const fn () callconv(.c) void = undefined,
};

/// The parameter of a native method is `JNIEnv *env`. `JNIEnv` is
/// itself `const struct JNINativeInterface_ *`, so `env` is a
/// pointer to a pointer to the table: one dereference reaches the
/// table.
const JNIEnv = *const *const JNINativeInterface;
/// `jclass`, `jobject` and `jstring` are all opaque pointers to
/// runtime objects. Zig will not pass an opaque type by value across
/// an exported C boundary, so they are carried as `*anyopaque` — the
/// same representation, typed so the ABI matches.
const jclass = ?*anyopaque;
const jobject = ?*anyopaque;
const jint = c_int;
const jstring = ?*anyopaque;

/// The JNI function table slot indices. These are fixed by the JNI
/// specification and are the same on every platform and ABI.
///
/// The numbers are the byte offsets of the slots in the JDK's own
/// `jni.h`, divided by the size of a pointer:
///
///   GetDirectBufferAddress  1840 / 8 = 230
///   GetDirectBufferCapacity 1848 / 8 = 231
///   NewStringUTF            1336 / 8 = 167
///
/// `scripts/check-jni-slots.py` recomputes these from the JDK's
/// header and compares them with the ones here, the same way it does
/// for the 100x engine's binding.
const GET_DIRECT_BUFFER_ADDRESS: usize = 230;
const GET_DIRECT_BUFFER_CAPACITY: usize = 231;
const NEW_STRING_UTF: usize = 167;

/// The JNI function-table type for one slot.
///
/// The table is a sequence of function pointers, so slot N lives at
/// offset `N * @sizeOf(usize)`. Each slot has a fixed signature, so
/// the three we use are spelled out rather than being fetched
/// through a generic table type — Zig needs the function-pointer
/// type known at compile time to call through it.
const GetDirectBufferAddressFn = *const fn (JNIEnv, jobject) callconv(.c) ?[*]u8;
const GetDirectBufferCapacityFn = *const fn (JNIEnv, jobject) callconv(.c) jint;
const NewStringUtfFn = *const fn (JNIEnv, [*]const u8) callconv(.c) jstring;

/// Reads one slot out of the JNI function table.
inline fn slot(comptime T: type, env: JNIEnv, index: usize) T {
    const table: [*]const T = @ptrCast(@alignCast(env.*));
    return table[index];
}

export fn Java_com_meshlit_terminal_nativ_NativeParser_nativeParse(
    env: JNIEnv,
    clazz: jclass,
    input_buffer: jobject,
    input_length: jint,
    out_action_buffer: jobject,
) jint {
    _ = clazz;

    const get_address = slot(GetDirectBufferAddressFn, env, GET_DIRECT_BUFFER_ADDRESS);
    const in_ptr = get_address(env, input_buffer);
    const out_ptr = get_address(env, out_action_buffer);
    if (in_ptr == null or out_ptr == null) return -1;

    const get_capacity = slot(GetDirectBufferCapacityFn, env, GET_DIRECT_BUFFER_CAPACITY);
    const out_cap = get_capacity(env, out_action_buffer);

    const input: []const u8 = in_ptr.?[0..@intCast(input_length)];
    var buffer = parser.ActionBuffer.initBorrowed(
        std.heap.page_allocator,
        @as([*]i32, @ptrCast(@alignCast(out_ptr.?))),
        @intCast(out_cap),
    );
    defer buffer.deinit();

    parser.parse(input, &buffer);
    return @intCast(buffer.length);
}

export fn Java_com_meshlit_terminal_nativ_NativeParser_nativeVersion(
    env: JNIEnv,
    clazz: jclass,
) jstring {
    _ = clazz;
    const new_string = slot(NewStringUtfFn, env, NEW_STRING_UTF);
    return new_string(env, "vt_native/0.2.0-zig");
}
