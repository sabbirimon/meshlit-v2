package com.meshlit.desktop.hundredx

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest

/**
 * The 100x engine, as the desktop host sees it.
 *
 * The engine is the Zig port of the `100x-engineer-skill` workflow
 * engine. Its rules live in the engine, not here: this object loads
 * the native library, verifies it, and hands it a run entry. Nothing
 * in this file decides whether a run is ready to ship.
 *
 * The library is verified before it is loaded. The checksum comes
 * from a manifest written by the build that made the library, so a
 * library that was swapped, half-written or built from something else
 * is a refusal rather than a run.
 *
 * The host has no fallback. If the library is missing or does not
 * match, the engine is unavailable and the host says so. A host that
 * re-implemented the rules would be a second implementation that
 * could disagree with the first.
 */
object HundredX {
    /** The version the host expects the engine to report. */
    const val EXPECTED_RUNTIME: String = "hundredx/1.0.0"

    /** The largest library the host will look at. */
    private const val MAX_LIBRARY_BYTES: Long = 32L * 1024 * 1024

    /** The largest manifest the host will read. */
    private const val MAX_MANIFEST_BYTES: Long = 262144L

    private val json = Json { ignoreUnknownKeys = true }

    /** The path the resources live in. */
    private val resources: Path
        get() = Path.of(
            System.getProperty("compose.application.resources.dir", "desktopApp/build/local-resources")
        )

    /**
     * The loaded state of the library.
     *
     * `null` means the engine is unavailable and the reason says why.
     */
    private sealed interface Availability {
        data class Ready(val version: String) : Availability
        data class Unavailable(val reason: String) : Availability
    }

    @Volatile
    private var availability: Availability? = null

    /** The reason the engine is unavailable, or null when it is ready. */
    val unavailableReason: String?
        get() = when (val state = load()) {
            is Availability.Ready -> null
            is Availability.Unavailable -> state.reason
        }

    /** Whether the engine is ready to answer. */
    val available: Boolean
        get() = load() is Availability.Ready

    /**
     * Loads the library, once.
     *
     * The check is repeated on every call so a library that was
     * replaced after the first load is still caught: the checksum is
     * cheap next to the rules it guards.
     */
    private fun load(): Availability {
        availability?.let { return it }
        synchronized(this) {
            availability?.let { return it }
            val loaded = loadFresh()
            availability = loaded
            return loaded
        }
    }

    /**
     * Verifies and loads the library.
     *
     * The steps are in order: the manifest is read, the library's
     * bytes are hashed and compared with it, and only then is the
     * library loaded and asked for its version.
     */
    private fun loadFresh(): Availability {
        val manifestPath = resources.resolve("local/100x-engine.json")
        if (!Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
            return Availability.Unavailable(
                "The 100x engine's manifest is missing. Run scripts/build-desktop-100x.py to build it."
            )
        }
        if (Files.size(manifestPath) > MAX_MANIFEST_BYTES) {
            return Availability.Unavailable("The 100x engine's manifest is oversized.")
        }
        val manifest = runCatching {
            json.parseToJsonElement(manifestPath.toFile().readText()).jsonObject
        }.getOrNull() ?: return Availability.Unavailable("The 100x engine's manifest is not readable JSON.")

        val expected = manifest["sha256"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            ?: return Availability.Unavailable("The 100x engine's manifest has no usable checksum.")

        val libraryName = manifest["library"]?.jsonPrimitive?.contentOrNull
            ?: return Availability.Unavailable("The 100x engine's manifest names no library.")
        // The name comes from the manifest, so it is checked: a name
        // with a path in it would make the host load something else.
        if (!libraryName.matches(Regex("[A-Za-z0-9._+-]+"))) {
            return Availability.Unavailable("The 100x engine's manifest names an unusable library.")
        }
        val library = resources.resolve("local/$libraryName")
        if (!Files.isRegularFile(library, LinkOption.NOFOLLOW_LINKS)) {
            return Availability.Unavailable("The 100x engine's library is missing.")
        }
        if (Files.size(library) > MAX_LIBRARY_BYTES) {
            return Availability.Unavailable("The 100x engine's library is oversized.")
        }

        val actual = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(library, LinkOption.NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return Availability.Unavailable("The 100x engine's library could not be read.")

        if (actual != expected) {
            return Availability.Unavailable("The 100x engine's library does not match its checksum.")
        }

        val version = runCatching {
            System.load(library.toAbsolutePath().toString())
            NativeEngine.nativeVersion()
        }.getOrNull() ?: return Availability.Unavailable("The 100x engine's library could not be loaded.")

        if (version != EXPECTED_RUNTIME) {
            return Availability.Unavailable(
                "The 100x engine reports $version, and the host expects $EXPECTED_RUNTIME."
            )
        }
        return Availability.Ready(version)
    }

    /**
     * The engine's version, or null when the engine is unavailable.
     */
    fun runVersion(): String? {
        if (!available) return null
        return runCatching { NativeEngine.nativeVersion() }.getOrNull()
    }

    /**
     * The final message for a run entry.
     *
     * The entry is upstream's run entry as JSON. The message is the
     * one upstream's `chatSummary` prints, word for word: the
     * differential parity harness proves the two agree over a
     * corpus of runs.
     *
     * Returns null when the engine is unavailable or refused the
     * entry. The caller shows the refusal; it does not fall back to
     * anything of its own.
     */
    fun finalMessage(entry: String): String? {
        if (!available) return null
        require(entry.length <= MAX_ENTRY_CHARS) { "The run entry is too long." }
        return runCatching { NativeEngine.nativeFinalMessage(entry) }.getOrNull()
    }

    /**
     * The verifier's verdict for a run entry.
     *
     * Errors stop a run finishing. Warnings are the owner's call.
     */
    fun verify(entry: String): Verdict? {
        if (!available) return null
        require(entry.length <= MAX_ENTRY_CHARS) { "The run entry is too long." }
        val answer = runCatching { NativeEngine.nativeVerify(entry) }.getOrNull() ?: return null
        return runCatching {
            val obj = json.parseToJsonElement(answer).jsonObject
            Verdict(
                errors = obj["errors"]?.jsonArray?.map { it.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty(),
                warnings = obj["warnings"]?.jsonArray?.map { it.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty(),
            )
        }.getOrNull()
    }

    /** The look-first alerts for a run entry, worst first. */
    fun lookFirst(entry: String): List<Alert> {
        if (!available) return emptyList()
        require(entry.length <= MAX_ENTRY_CHARS) { "The run entry is too long." }
        val answer = runCatching { NativeEngine.nativeLookFirst(entry) }.getOrNull() ?: return emptyList()
        return runCatching {
            json.parseToJsonElement(answer).jsonArray.map { element ->
                val obj = element.jsonObject
                Alert(
                    kind = obj["kind"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Whether an evidence pointer points at something a reader can check.
     *
     * This is upstream's `pointsAtSomething`, unchanged: a commit, a
     * file, a command in backticks or a number.
     */
    fun evidencePointsAtSomething(pointer: String): Boolean {
        if (!available) return false
        require(pointer.length <= MAX_ENTRY_CHARS) { "The pointer is too long." }
        return runCatching { NativeEngine.nativeEvidencePointsAtSomething(pointer) }.getOrDefault(false)
    }

    /** The largest run entry the host hands over. */
    private const val MAX_ENTRY_CHARS: Int = 8 * 1024 * 1024
}

/**
 * The verifier's verdict on a run.
 *
 * Errors stop the run finishing. Warnings are the owner's call: the
 * engine says what it saw and leaves the decision alone.
 */
data class Verdict(val errors: List<String>, val warnings: List<String>) {
    /** Whether the run may finish. */
    val mayFinish: Boolean get() = errors.isEmpty()
}

/**
 * One thing to know before the good news.
 *
 * The kind is the short name the engine counts by; the text is what
 * the owner reads.
 */
data class Alert(val kind: String, val text: String)
