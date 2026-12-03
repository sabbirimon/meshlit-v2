package com.meshlit.ui.modern

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.meshlit.BuildConfig
import com.meshlit.updates.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val CHECK_INTERVAL_MS = 24*60*60*1000L
private val updatesRestricted get() = BuildConfig.PLAY_REVIEW || BuildConfig.CORE_CANDIDATE

@Composable private fun updatePrefs(): SharedPreferences {
    val context = LocalContext.current.applicationContext
    return remember(context) { context.getSharedPreferences("android-app-updates",Context.MODE_PRIVATE) }
}

@Composable private fun <T> observePref(prefs: SharedPreferences, key: String, read: () -> T): State<T> =
    produceState(read(),prefs,key) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { _, changed -> if (changed == key) value=read() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        value=read()
        awaitDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

private suspend fun checkAndRemember(prefs: SharedPreferences): AndroidRelease? {
    val checked = latestAndroidRelease(BuildConfig.USE_NEW_UI,BuildConfig.DEBUG)
    val summary = when {
        checked == null -> "No matching APK was found."
        checked.afterPrivateBaseline -> "${checked.tag} has an APK to review."
        else -> "${checked.tag} predates the private Android source checkpoint."
    }
    prefs.edit().putLong("last_attempt",System.currentTimeMillis()).putString("result",summary).apply()
    return checked
}

/** Installed only in the visible shared Meshlit activity, after its first-use agreement. */
@Composable internal fun ForegroundAppUpdateChecks() {
    if (updatesRestricted) return
    val prefs=updatePrefs()
    val enabled by observePref(prefs,"automatic"){prefs.getBoolean("automatic",false)}
    val owner=LocalLifecycleOwner.current
    LaunchedEffect(enabled,owner) {
        if (!enabled) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val elapsed=(System.currentTimeMillis()-prefs.getLong("last_attempt",0L)).coerceIn(0L,CHECK_INTERVAL_MS)
                delay(CHECK_INTERVAL_MS-elapsed)
                try { checkAndRemember(prefs) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { prefs.edit().putLong("last_attempt",System.currentTimeMillis())
                    .putString("result",e.localizedMessage ?: "Automatic check failed.").apply() }
            }
        }
    }
}

@Composable internal fun AndroidAppUpdateDialog(close: () -> Unit) {
    AlertDialog(onDismissRequest=close,title={Text("Application updates")},
        text={Column(Modifier.verticalScroll(rememberScrollState())) { AndroidAppUpdatePanel() }},
        confirmButton={TextButton(onClick=close){Text("Close")}})
}

@Composable internal fun AndroidAppUpdatePanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = updatePrefs()
    val auto by observePref(prefs,"automatic") { prefs.getBoolean("automatic",false) }
    val previousResult by observePref(prefs,"result") { prefs.getString("result",null) }
    val installed = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    var checked by remember { mutableStateOf(false) }
    var release by remember { mutableStateOf<AndroidRelease?>(null) }
    var verified by remember { mutableStateOf<VerifiedAppUpdate?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    SettingsFeatureSection("Meshlit app updates") {
        Text("Installed ${installed.versionName} · build ${PackageInfoCompat.getLongVersionCode(installed)} · ${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown ABI"}")
        if (updatesRestricted) {
            Text("Get updates for this restricted build through its original distribution channel.")
            return@SettingsFeatureSection
        }
        Text("Check public Meshlit Android releases on GitHub. A check sends a release-list request. Downloading an APK requires a separate choice.",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text("Check daily while Meshlit is open",Modifier.weight(1f))
            Switch(auto,{prefs.edit().putBoolean("automatic",it).apply()},modifier=Modifier.semantics {
                contentDescription="Check daily while Meshlit is open"
            })
        }
        if (!checked) previousResult?.let { Text("Last check · $it",style=MaterialTheme.typography.bodySmall) }
        OutlinedButton(enabled=task==null,onClick={
            task=scope.launch {
                release=null; verified=null; checked=false; message=null
                try {
                    release=checkAndRemember(prefs)
                    checked=true
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message=e.localizedMessage ?: "Release check failed." }
                finally { task=null }
            }
        }) { Text(if (checked) "Check again" else "Check for updates") }
        if (checked && release==null) Text("No matching Android APK with a published SHA-256 was found in the latest 100 releases.")
        release?.let { candidate ->
            Text(candidate.tag + if (candidate.preview) " · preview" else "")
            Text("${candidate.name} · ${(candidate.size+1048575)/1048576} MiB · published ${candidate.published.toString().take(10)}")
            SelectionContainer { Text("SHA-256 ${candidate.sha256}",style=MaterialTheme.typography.bodySmall) }
            if (!candidate.afterPrivateBaseline) {
                Text("This release predates the private Android source checkpoint. Keep the installed build.")
            } else if (verified == null) {
                Text("Download to verify the Android package, signing certificate and build number.")
                Button(enabled=task==null,onClick={
                    task=scope.launch {
                        message=null
                        try { verified=stageAndroidUpdate(context,candidate) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { message=e.localizedMessage ?: "APK verification failed." }
                        finally { task=null }
                    }
                }) { Text("Download and verify APK") }
            }
        }
        verified?.let { apk ->
            Text("Verified ${apk.version} · build ${apk.code}. Android will ask you to confirm installation.")
            Button(onClick={
                try {
                    val apkUri=FileProvider.getUriForFile(context,"${context.packageName}.fileprovider",apk.file)
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(apkUri,"application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    message="Android installer opened. Return here if you cancel."
                } catch (e: Exception) { message=e.localizedMessage ?: "Android installer could not open." }
            }) { Text("Open Android installer") }
        }
        if (task != null) {
            LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            TextButton(onClick={task?.cancel()}) { Text("Cancel request") }
        }
        message?.let { Text(it,Modifier.padding(top=4.dp)) }
    }
}
