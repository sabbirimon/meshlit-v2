package com.meshlit.updates

import java.time.Instant
import kotlinx.serialization.json.*

internal const val RELEASE_SECTION = "https://github.com/sabbirimon/meshlit/releases"
private const val MAX_APK_BYTES = 1024L * 1024 * 1024
// The private Android line includes changes through this commit (469390a).
internal val privateSourceBaseline: Instant = Instant.parse("2026-12-03T06:29:29Z")

internal data class AndroidRelease(val tag: String, val name: String, val url: String, val size: Long,
    val sha256: String, val published: Instant, val preview: Boolean) {
    val afterPrivateBaseline get() = published > privateSourceBaseline
}

internal fun selectAndroidRelease(json: String, supportedAbis: List<String>, v2: Boolean, debug: Boolean): AndroidRelease? {
    val releases = Json.parseToJsonElement(json).jsonArray
    val abis = supportedAbis.map { if (it == "arm64-v8a") "arm64" else it } + "universal"
    fun field(obj: JsonObject, key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull
    return releases.asSequence().mapNotNull { item ->
        val r = item as? JsonObject ?: return@mapNotNull null
        if ((r["draft"] as? JsonPrimitive)?.booleanOrNull != false) return@mapNotNull null
        val tag = field(r, "tag_name")?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,96}")) } ?: return@mapNotNull null
        val date = field(r, "published_at")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return@mapNotNull null
        (r["assets"] as? JsonArray).orEmpty().mapNotNull asset@ { raw ->
            val a = raw as? JsonObject ?: return@asset null
            val name = field(a, "name")?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,180}\\.apk",RegexOption.IGNORE_CASE)) } ?: return@asset null
            val lower = name.lowercase()
            if (!("meshlit" in lower) || listOf("playreview","play-review","production","core").any { it in lower }) return@asset null
            if (("v1" in lower && v2) || ("v2" in lower && !v2) || (!debug && "debug" in lower)) return@asset null
            val abi = listOf("arm64", "x86_64", "armeabi-v7a", "universal", "x86").firstOrNull { it in lower } ?: return@asset null
            val rank = abis.indexOf(abi).takeIf { it >= 0 } ?: return@asset null
            val url = "$RELEASE_SECTION/download/$tag/$name"
            if (field(a,"browser_download_url") != url || field(a,"state") != "uploaded") return@asset null
            val digest = field(a,"digest")?.takeIf { it.matches(Regex("sha256:[0-9a-f]{64}")) }?.substringAfter(':') ?: return@asset null
            val size = (a["size"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..MAX_APK_BYTES } ?: return@asset null
            rank to AndroidRelease(tag,name,url,size,digest,date,(r["prerelease"] as? JsonPrimitive)?.booleanOrNull == true)
        }.minByOrNull { it.first }?.second
    }.maxByOrNull { it.published }
}


internal fun requireNewerMatchingPackage(expected: String, actual: String, installedCode: Long, updateCode: Long,
    currentSigners: Set<String>, updateSigners: Set<String>) {
    require(expected == actual) { "This APK belongs to another Android application or flavor." }
    require(updateCode > installedCode) { "APK build $updateCode is not newer than installed build $installedCode." }
    require(currentSigners.isNotEmpty() && currentSigners == updateSigners) { "APK signing certificate differs from this installation." }
}
