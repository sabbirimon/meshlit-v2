package com.meshlit.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/**
 * The ARTEX companion panel.
 *
 * ARTEX is an operator-run platform, so this panel never starts it, never
 * creates an account and never stores ARTEX's admin password. The operator
 * supplies the address and signs in with the password they already set during
 * ARTEX's own setup; Meshlit exchanges it for a session token and keeps only
 * that token, for this session.
 */
@Composable internal fun ArtexPanel(
    onSendToComposer: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var address by remember { mutableStateOf("http://127.0.0.1:8787") }
    var password by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var base by remember { mutableStateOf<ArtexBase?>(null) }
    var tasks by remember { mutableStateOf(emptyList<ArtexTask>()) }
    var activeTaskId by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var diagnostic by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun withClient(block: (ArtexClient) -> Unit) {
        val parsed = base
        val current = token
        if (parsed == null || current.isBlank()) {
            diagnostic = "Sign in to ARTEX first."
            return
        }
        busy = true; diagnostic = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { ArtexClient.open(parsed, current).use(block) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                diagnostic = when (e) {
                    is ArtexFailure -> e.message
                    else -> "ARTEX could not be reached. Check that it is running and that the address is correct."
                }
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("ARTEX companion", style = MaterialTheme.typography.h6)
        Text("ARTEX is an autonomous penetration-testing platform you run yourself. Meshlit talks to your own ARTEX server over its documented API; it does not install ARTEX, copy its code or replace its dashboard. ARTEX keeps its own sandbox, approval gates and tool execution.",
            style = MaterialTheme.typography.body2)

        Text("1 · Address and sign-in", style = MaterialTheme.typography.h6)
        OutlinedTextField(address, { address = it.take(2048); token = ""; base = null },
            label = { Text("ARTEX base address") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Text("ARTEX serves plain HTTP on loopback by default, so http://127.0.0.1:8787 is correct for a local instance. A remote ARTEX must use HTTPS.",
            style = MaterialTheme.typography.caption)
        OutlinedTextField(password, { password = it.take(512) }, label = { Text("ARTEX admin password · not stored") },
            modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation())
        Button({
            val parsed = runCatching { ArtexClient.parse(address.trim()) }.getOrElse {
                diagnostic = it.message ?: "Enter a valid ARTEX address."; return@Button
            }
            busy = true; diagnostic = null
            scope.launch {
                try {
                    val issued = withContext(Dispatchers.IO) { ArtexClient.open(parsed, "probe").let { client ->
                        client.use { client.authStatus() }
                    } }
                    if (!issued) {
                        diagnostic = "ARTEX has no admin password yet. Complete ARTEX's own /setup first, then sign in here."
                        return@launch
                    }
                    val sessionToken = withContext(Dispatchers.IO) { ArtexClient.open(parsed, "probe").use { it.login(password) } }
                    token = sessionToken; base = parsed; password = ""
                    status = "Signed in to ARTEX."
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (e: Exception) {
                    diagnostic = when (e) {
                        is ArtexFailure -> e.message
                        else -> "ARTEX could not be reached or the password was rejected."
                    }
                } finally { busy = false }
            }
        }, enabled = !busy && address.isNotBlank() && password.isNotBlank()) { Text(if (busy) "Signing in…" else "Sign in to ARTEX") }
        status?.let { Text(it, style = MaterialTheme.typography.caption) }

        if (token.isNotBlank()) {
            Divider()
            Text("2 · Tasks", style = MaterialTheme.typography.h6)
            Row {
                TextButton({
                    withClient { client ->
                        val result = client.tasks()
                        tasks = result.tasks; activeTaskId = result.activeTaskId
                        status = "${result.tasks.size} tasks · active ${result.activeTaskId.ifBlank { "none" }}"
                    }
                }, enabled = !busy) { Text("Refresh tasks") }
                TextButton({
                    withClient { client ->
                        status = "ARTEX reported " + client.findings().length + " characters of findings."
                    }
                }, enabled = !busy) { Text("Fetch findings") }
                TextButton({ token = ""; base = null; tasks = emptyList(); status = null; reply = null }, enabled = !busy) { Text("Sign out") }
            }
            tasks.forEach { task ->
                Surface(elevation = 1.dp) { Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(if (task.name.isBlank()) task.id else task.name)
                    Text("Status ${task.status} · findings ${task.findings.ifBlank { "none reported" }}", style = MaterialTheme.typography.caption)
                    Text("Tokens in ${task.inputTokens} / out ${task.outputTokens}", style = MaterialTheme.typography.caption)
                    if (task.goal.isNotBlank()) Text(task.goal, style = MaterialTheme.typography.caption)
                    Row {
                        ArtexControl.entries.forEach { control ->
                            TextButton({
                                withClient { client ->
                                    client.control(task.id, control)
                                    status = "${control.label} sent for task ${task.id}."
                                }
                            }, enabled = !busy) { Text(control.label) }
                        }
                    }
                } }
            }
            if (tasks.isEmpty()) Text("No task list yet. Refresh to read ARTEX's own task inventory.",
                style = MaterialTheme.typography.caption)

            Divider()
            Text("3 · Send a command", style = MaterialTheme.typography.h6)
            OutlinedTextField(message, { message = it.take(65536) }, label = { Text("Message to the ARTEX agent") },
                modifier = Modifier.fillMaxWidth().height(140.dp))
            Row {
                Button({
                    val text = message.trim()
                    if (text.isBlank()) { diagnostic = "Type a message first."; return@Button }
                    withClient { client ->
                        val result = client.chat(text, activeTaskId.takeIf { it.isNotBlank() })
                        reply = result.reply
                        status = when {
                            result.answered -> "ARTEX replied inline (mode ${result.mode})."
                            result.mode == "llm" -> "ARTEX accepted the message and its agent is working on it. This is not an answer yet."
                            else -> "ARTEX accepted the message (status ${result.status}). This is not an answer yet."
                        }
                        message = ""
                    }
                }, enabled = !busy && message.isNotBlank()) { Text(if (busy) "Sending…" else "Send to ARTEX") }
                TextButton({
                    if (message.isNotBlank()) { onSendToComposer(message); status = "The message was moved to the chat composer." }
                }, enabled = !busy) { Text("Move to chat composer") }
            }
            reply?.let { text ->
                Surface(elevation = 1.dp) { Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text("ARTEX reply", style = MaterialTheme.typography.h6)
                    SelectionContainer { Text(text) }
                    TextButton({ clipboard.setText(AnnotatedString(text)) }) { Text("Copy reply") }
                } }
            }
        }

        diagnostic?.let { Text(it, color = MaterialTheme.colors.error) }
        Divider()
        Text("Scope and safety: ARTEX executes tools against targets under its own target gate and approval controls. Meshlit only relays messages and reads status; it adds no authority of its own. Only point ARTEX at systems you are authorised to test.",
            style = MaterialTheme.typography.caption)
        Text("Licence: ARTEX is AGPL-3.0 and is run as a separate service. Meshlit implements ARTEX's API independently and vendors none of its source, dashboard or assets.",
            style = MaterialTheme.typography.caption)
    }
}
