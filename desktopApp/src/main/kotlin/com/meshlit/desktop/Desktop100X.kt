package com.meshlit.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.meshlit.desktop.hundredx.HundredX
import com.meshlit.desktop.hundredx.Verdict
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path

/**
 * The 100x panel: the build workflow's own verdict on a run entry.
 *
 * The panel is thin on purpose. The rules live in the native engine,
 * and the host is the engine's caller: it hands the engine an entry,
 * and it shows what the engine answered. The panel does not decide
 * whether a run is ready to ship, and it does not fall back to
 * anything of its own when the engine is unavailable — an unavailable
 * engine is a refusal the owner reads, not a gap the panel fills in.
 */

private const val MAX_ENTRY_CHARS = 8 * 1024 * 1024

/** A run entry the owner can edit and run. */
private const val SAMPLE_ENTRY = """{
  "title": "Glow",
  "pitch": "A desktop app that turns a folder of shots into one page.",
  "verdict": "ship",
  "verdictWhy": "it works",
  "runCmd": "npm start",
  "url": "http://localhost:3000",
  "tryFirst": ["npm install", "npm start"]
}"""

/**
 * The entry, read from a file the owner picked.
 *
 * The file is read whole and bounded: an entry larger than the
 * engine's own limit is refused rather than truncated, because a
 * truncated entry is a different run.
 */
private fun readEntry(path: String): String {
    val file = Path.of(path)
    require(Files.isRegularFile(file)) { "The run entry is not a file." }
    val size = Files.size(file)
    require(size <= MAX_ENTRY_CHARS) { "The run entry is larger than the engine's limit." }
    return Files.readString(file)
}

/** The entry, built from the fields the panel offers. */
private fun buildEntry(
    title: String,
    pitch: String,
    verdict: String,
    verdictWhy: String,
): String = buildJsonObject {
    put("title", title)
    put("pitch", pitch)
    put("verdict", verdict)
    put("verdictWhy", verdictWhy)
}.toString()

@Composable internal fun HundredXPanel() {
    var entryText by remember { mutableStateOf(SAMPLE_ENTRY) }
    var title by remember { mutableStateOf("Glow") }
    var pitch by remember { mutableStateOf("A desktop app that turns a folder of shots into one page.") }
    var verdict by remember { mutableStateOf("ship") }
    var verdictWhy by remember { mutableStateOf("it works") }
    var useForm by remember { mutableStateOf(false) }
    var useFile by remember { mutableStateOf(false) }
    var filePath by remember { mutableStateOf("") }

    var message by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<Verdict?>(null) }
    var alerts by remember { mutableStateOf<List<com.meshlit.desktop.hundredx.Alert>>(emptyList()) }
    var failure by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    val reason = HundredX.unavailableReason
    Text("100x build workflow · native engine", style = MaterialTheme.typography.h6)
    Text(
        "The engine judges a run entry and says what must be fixed before the run may finish. " +
            "The rules are the engine's own: this panel hands the entry over and shows what came back."
    )

    if (reason != null) {
        Text("The engine is unavailable: $reason", color = MaterialTheme.colors.error)
        Text(
            "Build it with scripts/build-desktop-100x.py. Until then the panel answers nothing, " +
                "because a second implementation of the rules could disagree with the first.",
            style = MaterialTheme.typography.caption,
        )
        return
    }
    Text("Engine ${HundredX.runVersion()}", style = MaterialTheme.typography.caption)

    Row {
        TextButton({ useForm = !useForm; useFile = false }, enabled = !running) { Text("Entry form") }
        TextButton({ useFile = !useFile; useForm = false }, enabled = !running) { Text("Entry file") }
    }

    if (useFile) {
        OutlinedTextField(
            filePath, { filePath = it.take(4096); message = null; report = null; alerts = emptyList() },
            label = { Text("Run entry · path to a JSON file") }, modifier = Modifier.fillMaxWidth(), enabled = !running,
        )
    } else if (useForm) {
        OutlinedTextField(title, { title = it.take(512); message = null }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth(), enabled = !running)
        OutlinedTextField(pitch, { pitch = it.take(4096); message = null }, label = { Text("Pitch · one sentence") }, modifier = Modifier.fillMaxWidth(), enabled = !running)
        Row {
            listOf("ship", "iterate", "kill").forEach { name ->
                TextButton({ verdict = name; message = null }, enabled = !running) { Text((if (verdict == name) "✓ " else "") + name) }
            }
        }
        OutlinedTextField(verdictWhy, { verdictWhy = it.take(4096); message = null }, label = { Text("Why the verdict") }, modifier = Modifier.fillMaxWidth(), enabled = !running)
    } else {
        OutlinedTextField(
            entryText,
            { entryText = it.take(MAX_ENTRY_CHARS); message = null; report = null; alerts = emptyList() },
            label = { Text("Run entry · JSON") }, modifier = Modifier.fillMaxWidth(), maxLines = 12, enabled = !running,
        )
    }

    Row {
        Button({
            running = true; failure = null; message = null; report = null; alerts = emptyList()
            val text = if (useFile) filePath else if (useForm) buildEntry(title, pitch, verdict, verdictWhy) else entryText
            val fromFile = useFile
            job = scope.launch {
                try {
                    val entry = withTimeout(10_000) { withContext(Dispatchers.Default) {
                        if (fromFile) readEntry(text) else text
                    } }
                    val answer = withTimeout(10_000) { withContext(Dispatchers.Default) {
                        val m = HundredX.finalMessage(entry)
                        val v = HundredX.verify(entry)
                        val a = HundredX.lookFirst(entry)
                        Triple(m, v, a)
                    } }
                    message = answer.first
                    report = answer.second
                    alerts = answer.third
                    if (message == null && report == null) failure = "The engine refused the entry."
                } catch (e: TimeoutCancellationException) {
                    failure = "The engine exceeded the ten-second deadline."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failure = e.message?.take(240) ?: e.javaClass.simpleName
                } finally {
                    running = false
                }
            }
        }, enabled = !running) { Text("Run the engine") }
        TextButton({ job?.cancel(); message = null; report = null; alerts = emptyList() }, enabled = running) { Text("Stop") }
    }

    failure?.let { Text("The engine failed: $it", color = MaterialTheme.colors.error) }

    message?.let {
        Text("Final message", style = MaterialTheme.typography.subtitle2)
        Text(it)
    }

    report?.let { v ->
        Text("Verdict", style = MaterialTheme.typography.subtitle2)
        if (v.errors.isEmpty() && v.warnings.isEmpty()) {
            Text("No errors and no warnings: the run may finish.")
        }
        v.errors.forEach { Text("Error · $it", color = MaterialTheme.colors.error) }
        v.warnings.forEach { Text("Warning · $it", color = MaterialTheme.colors.onSurface) }
        Text(
            if (v.mayFinish) "The run may finish." else "The run may not finish until the errors are fixed.",
            style = MaterialTheme.typography.caption,
        )
    }

    if (alerts.isNotEmpty()) {
        Text("Look first", style = MaterialTheme.typography.subtitle2)
        alerts.forEach { Text("· ${it.text}") }
    }

    Text(
        "Errors stop a run finishing. Warnings are the owner's call. " +
            "The engine runs locally: no browser, no shell, no network.",
        style = MaterialTheme.typography.caption,
    )
}
