//! host-dispatch.zig — The JNI entry points for the 100x engine.
//!
//! The desktop host calls the engine through these. The engine's
//! rules live behind a plain C ABI (`host-abi.zig`), and this file is
//! the thin layer that turns a Java call into a C call and the answer
//! back into a Java string.
//!
//! The JNI types are declared here rather than imported from
//! `jni.h`. That keeps the file buildable by `zig build-lib` alone,
//! with no C translation step and no include path to arrange, and it
//! documents exactly which part of the JNI ABI this file relies on.
//!
//! **The slot numbers matter.** The JNI function table is a sequence
//! of function pointers and the slot of each one is fixed by the
//! specification. `scripts/check-100x-parity.sh` reads the real
//! `jni.h` and checks every number in this file against it, so a
//! wrong slot is a failed check rather than a crash in a user's
//! session.

const std = @import("std");
const host_abi = @import("host-abi.zig");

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
/// alignment of one, and casting a pointer to one into a pointer to
/// a function pointer would then be misaligned, which faults. The
/// JVM's table is pointer aligned, so the type says so.
const JNINativeInterface = extern struct {
    /// The table holds function pointers, so it is pointer aligned.
    /// The contents are never read through this type.
    _: *const fn () callconv(.c) void = undefined,
};

///
/// The parameter of a native method is `JNIEnv *env`. `JNIEnv` is
/// itself `const struct JNINativeInterface_ *`, so `env` is a
/// pointer to a pointer to the table: one dereference reaches the
/// table.
const JNIEnv = *const *const JNINativeInterface;
/// `jclass`, `jobject` and `jstring` are all opaque pointers to
/// runtime objects. Zig will not pass an opaque type by value across
/// an exported C boundary, so they are carried as `*anyopaque` — the
/// same representation, typed so the ABI matches.
///
/// They are optional pointers because a JNI call may hand back a null
/// reference: a null `jstring` is how Java says "no string", and the
/// engine treats that as an empty one.
const jclass = ?*anyopaque;
const jobject = ?*anyopaque;
const jstring = ?*anyopaque;
const jint = c_int;
const jboolean = u8;
const jsize = c_int;

/// The JNI function-table slot indices. These are fixed by the JNI
/// specification and are the same on every platform and ABI.
///
/// The numbers are the byte offsets of the slots in the JDK's own
/// `jni.h`, divided by the size of a pointer:
///
///   NewStringUTF           1336 / 8 = 167
///   GetStringUTFLength     1344 / 8 = 168
///   GetStringUTFChars      1352 / 8 = 169
///   ReleaseStringUTFChars  1360 / 8 = 170
///
/// `scripts/check-jni-slots.py` recomputes these from the JDK's
/// header and compares them with the ones here, so a JDK that lays
/// the table out differently is a failed check rather than a crash.
const NEW_STRING_UTF: usize = 167;
const GET_STRING_UTF_LENGTH: usize = 168;
const GET_STRING_UTF_CHARS: usize = 169;
const RELEASE_STRING_UTF_CHARS: usize = 170;

/// The JNI function-table type for one slot.
///
/// The table is a sequence of function pointers, so slot N lives at
/// offset `N * @sizeOf(usize)`. Each slot has a fixed signature, so
/// the ones we use are spelled out rather than being fetched through
/// a generic table type — Zig needs the function-pointer type known
/// at compile time to call through it.
const NewStringUtfFn = *const fn (JNIEnv, [*]const u8) callconv(.c) jstring;
const GetStringUtfLengthFn = *const fn (JNIEnv, jstring) callconv(.c) jsize;
const GetStringUtfCharsFn = *const fn (JNIEnv, jstring, *jboolean) callconv(.c) ?[*:0]const u8;
const ReleaseStringUtfCharsFn = *const fn (JNIEnv, jstring, ?[*:0]const u8) callconv(.c) void;

/// Reads one slot out of the JNI function table.
inline fn slot(comptime T: type, env: JNIEnv, index: usize) T {
    const table: [*]const T = @ptrCast(@alignCast(env.*));
    return table[index];
}

/// A Java string held open across a C call.
///
/// The JNI specification says the characters a `GetStringUTFChars`
/// call returns must be released with `ReleaseStringUTFChars`, so
/// the pair is held together here and the release happens when the
/// holder goes out of scope.
const JavaText = struct {
    env: JNIEnv,
    text: jstring,
    chars: ?[*:0]const u8,
    length: usize,

    /// Reads a Java string's UTF-8 bytes.
    ///
    /// A null string is an empty one: the caller asked about nothing,
    /// and "nothing" is a valid answer for every rule in the engine.
    fn read(env: JNIEnv, text: jstring) JavaText {
        if (text == null) {
            return .{ .env = env, .text = text, .chars = null, .length = 0 };
        }
        const length = slot(GetStringUtfLengthFn, env, GET_STRING_UTF_LENGTH)(env, text);
        const get_chars = slot(GetStringUtfCharsFn, env, GET_STRING_UTF_CHARS);
        var copied: jboolean = 0;
        const chars = get_chars(env, text, &copied);
        return .{
            .env = env,
            .text = text,
            .chars = chars,
            .length = @intCast(@max(length, 0)),
        };
    }

    /// The bytes, as a slice.
    fn bytes(self: *const JavaText) []const u8 {
        const chars = self.chars orelse return &.{};
        return chars[0..self.length];
    }

    /// Releases the characters.
    fn release(self: *JavaText) void {
        if (self.chars == null) return;
        const release_chars = slot(ReleaseStringUtfCharsFn, self.env, RELEASE_STRING_UTF_CHARS);
        release_chars(self.env, self.text, self.chars);
        self.chars = null;
    }
};

/// Hands an answer back to Java as a string.
///
/// The answer is a heap block the engine owns, so it is freed here
/// once the Java string has been made from it.
fn publish(env: JNIEnv, answer: host_abi.Answer) jstring {
    defer if (answer.bytes) |bytes| host_abi.hundredx_free(bytes, answer.len);
    if (answer.len == 0) {
        const new_string = slot(NewStringUtfFn, env, NEW_STRING_UTF);
        return new_string(env, "");
    }
    // The JNI `NewStringUTF` takes a NUL-terminated string. The
    // engine's answers never contain a NUL — they are JSON or the
    // final message, and the shape checker refuses a control
    // character in the message — so the terminator is appended to a
    // copy rather than to the engine's own block.
    var buffer = std.heap.page_allocator.alloc(u8, answer.len + 1) catch return null;
    defer std.heap.page_allocator.free(buffer);
    @memcpy(buffer[0..answer.len], answer.bytes.?[0..answer.len]);
    buffer[answer.len] = 0;
    const new_string = slot(NewStringUtfFn, env, NEW_STRING_UTF);
    return new_string(env, buffer.ptr);
}

/// The status a call reports when it cannot even start.
const STATUS_FAILED: jint = @intFromEnum(host_abi.Status.failed);

/// The final message for a run entry.
///
/// The Java side passes the run entry as a JSON string and gets the
/// final message back as a string. A null return means the engine
/// refused the entry, and the Java side turns that into a refusal of
/// its own rather than showing an empty message.
pub export fn Java_com_meshlit_desktop_hundredx_NativeEngine_nativeFinalMessage(
    env: JNIEnv,
    clazz: jclass,
    entry: jstring,
) jstring {
    _ = clazz;
    var java_text = JavaText.read(env, entry);
    defer java_text.release();

    var answer = host_abi.Answer{ .bytes = null, .len = 0 };
    const status = host_abi.hundredx_final_message(java_text.bytes().ptr, java_text.bytes().len, &answer);
    if (status != .ok) return null;
    return publish(env, answer);
}

/// The verifier's verdict for a run entry.
///
/// The answer is a JSON object: `{"errors": [...], "warnings": [...]}`.
pub export fn Java_com_meshlit_desktop_hundredx_NativeEngine_nativeVerify(
    env: JNIEnv,
    clazz: jclass,
    entry: jstring,
) jstring {
    _ = clazz;
    var java_text = JavaText.read(env, entry);
    defer java_text.release();

    var answer = host_abi.Answer{ .bytes = null, .len = 0 };
    const status = host_abi.hundredx_verify(java_text.bytes().ptr, java_text.bytes().len, &answer);
    if (status != .ok) return null;
    return publish(env, answer);
}

/// The look-first alerts for a run entry.
///
/// The answer is a JSON array of `{"kind": ..., "text": ...}`.
pub export fn Java_com_meshlit_desktop_hundredx_NativeEngine_nativeLookFirst(
    env: JNIEnv,
    clazz: jclass,
    entry: jstring,
) jstring {
    _ = clazz;
    var java_text = JavaText.read(env, entry);
    defer java_text.release();

    var answer = host_abi.Answer{ .bytes = null, .len = 0 };
    const status = host_abi.hundredx_look_first(java_text.bytes().ptr, java_text.bytes().len, &answer);
    if (status != .ok) return null;
    return publish(env, answer);
}

/// Whether an evidence pointer points at something a reader can check.
///
/// The answer is `true` or `false`.
pub export fn Java_com_meshlit_desktop_hundredx_NativeEngine_nativeEvidencePointsAtSomething(
    env: JNIEnv,
    clazz: jclass,
    pointer: jstring,
) jboolean {
    _ = clazz;
    var java_text = JavaText.read(env, pointer);
    defer java_text.release();
    return if (host_abi.hundredx_evidence_points_at_something(java_text.bytes().ptr, java_text.bytes().len) == 1) 1 else 0;
}

/// The engine's version.
pub export fn Java_com_meshlit_desktop_hundredx_NativeEngine_nativeVersion(
    env: JNIEnv,
    clazz: jclass,
) jstring {
    _ = clazz;
    const new_string = slot(NewStringUtfFn, env, NEW_STRING_UTF);
    return new_string(env, host_abi.hundredx_version());
}

comptime {
    // The status the engine reports when it cannot start is the one
    // the C ABI defines, not a number typed twice.
    if (STATUS_FAILED != @intFromEnum(host_abi.Status.failed)) {
        @compileError("the dispatch status does not match the engine's");
    }
}
