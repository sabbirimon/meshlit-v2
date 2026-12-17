package com.meshlit.desktop.hundredx

/**
 * The JNI entry points of the 100x engine.
 *
 * The names here are the names the engine exports. `host-dispatch.zig`
 * in the engine writes them out as
 * `Java_com_meshlit_desktop_hundredx_NativeEngine_<name>`, so the
 * package and the class name are part of the ABI: renaming this
 * class without renaming the Zig exports breaks the binding, and
 * `scripts/check-100x-parity.sh` checks the two against each other.
 *
 * Nothing here is called directly. [HundredX] loads the library,
 * verifies its checksum and is the only caller.
 */
internal object NativeEngine {
    /**
     * The final message for a run entry.
     *
     * The entry is upstream's run entry as JSON, and the answer is
     * the message upstream's `chatSummary` would print. A null answer
     * means the engine refused the entry.
     */
    @JvmStatic external fun nativeFinalMessage(entry: String): String?

    /**
     * The verifier's verdict for a run entry.
     *
     * The answer is a JSON object: `{"errors": [...], "warnings": [...]}`.
     */
    @JvmStatic external fun nativeVerify(entry: String): String?

    /** The look-first alerts for a run entry, as a JSON array. */
    @JvmStatic external fun nativeLookFirst(entry: String): String?

    /** Whether an evidence pointer points at something a reader can check. */
    @JvmStatic external fun nativeEvidencePointsAtSomething(pointer: String): Boolean

    /** The engine's version. */
    @JvmStatic external fun nativeVersion(): String
}
