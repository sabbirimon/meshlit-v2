package com.meshlit.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

private const val RELEASE_API = "https://api.github.com/repos/sabbirimon/meshlit/releases?per_page=100"
private val stageLock = Mutex()

private suspend fun copyBounded(input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null): Long {
    val buffer = ByteArray(64 * 1024)
    var count = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n < 0) break
        count += n
        require(count <= limit) { "Response exceeds its expected size." }
        digest?.update(buffer,0,n)
        output.write(buffer,0,n)
    }
    return count
}

private suspend fun <T> get(url: String, asset: Boolean, read: suspend (InputStream) -> T): T {
    var uri = URI(url)
    repeat(4) {
        currentCoroutineContext().ensureActive()
        val allowed = if (asset) setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com") else setOf("api.github.com")
        require(uri.scheme == "https" && uri.host in allowed && uri.userInfo == null && uri.port in setOf(-1,443)) { "Unexpected release destination." }
        val http = uri.toURL().openConnection() as HttpURLConnection
        try {
            http.connectTimeout=15_000
            http.readTimeout=30_000
            http.instanceFollowRedirects=false
            http.setRequestProperty("User-Agent","Meshlit-Android-Updater")
            http.setRequestProperty("Accept",if (asset) "application/octet-stream" else "application/vnd.github+json")
            when (val code=http.responseCode) {
                200 -> return http.inputStream.use { read(it) }
                301,302,303,307,308 -> uri=uri.resolve(http.getHeaderField("Location") ?: error("Missing release redirect."))
                else -> error("Release server returned HTTP $code.")
            }
        } finally { http.disconnect() }
    }
    error("Too many release redirects.")
}

internal suspend fun latestAndroidRelease(v2: Boolean, debug: Boolean): AndroidRelease? = withContext(Dispatchers.IO) {
    val bytes = ByteArrayOutputStream()
    withTimeoutOrNull(45_000) { get(RELEASE_API,false) { copyBounded(it,bytes,6L*1024*1024) } }
        ?: error("Release-list request timed out.")
    selectAndroidRelease(bytes.toString("UTF-8"),Build.SUPPORTED_ABIS.toList(),v2,debug)
}

@Suppress("DEPRECATION")
private fun signers(info: PackageInfo): Set<String> {
    val certs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
    return certs.orEmpty().map { it.toCharsString() }.toSet()
}

internal data class VerifiedAppUpdate(val file: File, val version: String, val code: Long)

@Suppress("DEPRECATION")
internal suspend fun stageAndroidUpdate(context: Context, release: AndroidRelease): VerifiedAppUpdate = stageLock.withLock {
    withContext(Dispatchers.IO) {
        check(release.afterPrivateBaseline) { "This release predates the private source checkpoint." }
        val dir = File(context.cacheDir,"installers/meshlit-updates").apply { check(mkdirs() || isDirectory) }
        val expiry = System.currentTimeMillis() - 24*60*60*1000L
        dir.listFiles().orEmpty().filter { it.lastModified() < expiry }.forEach { it.delete() }
        require(dir.usableSpace > release.size + 64*1024*1024) { "More free storage is needed to verify this APK." }
        val part = File.createTempFile("verifying-", ".apk", dir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val count = withTimeoutOrNull(20*60_000L) {
                part.outputStream().use { out -> get(release.url,true) { copyBounded(it,out,release.size,digest) } }
            } ?: error("APK download timed out.")
            require(count == release.size && digest.digest().joinToString("") { "%02x".format(it) } == release.sha256) { "Downloaded APK failed its size or SHA-256 check." }
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val installed = pm.getPackageInfo(context.packageName,flags)
            val apk = pm.getPackageArchiveInfo(part.path,flags) ?: error("Android could not read the verified APK.")
            val code = PackageInfoCompat.getLongVersionCode(apk)
            requireNewerMatchingPackage(context.packageName,apk.packageName,PackageInfoCompat.getLongVersionCode(installed),code,signers(installed),signers(apk))
            currentCoroutineContext().ensureActive()
            val ready = File(dir,"${release.sha256}.apk")
            check(part.renameTo(ready)) { "Could not stage the verified APK." }
            VerifiedAppUpdate(ready,apk.versionName ?: "Unknown",code)
        } finally { part.delete() }
    }
}
