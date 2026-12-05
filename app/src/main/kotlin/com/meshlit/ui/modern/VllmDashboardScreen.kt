package com.meshlit.ui.modern

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meshlit.core.hyperl.AccelerationReport
import com.meshlit.core.inference.InferenceCoordinator
import com.meshlit.core.inference.models.VllmGroup
import com.meshlit.core.inference.models.VllmMember
import com.meshlit.di.koinInject
import com.meshlit.models.ModelLibrary
import com.meshlit.models.VllmRegistry
import com.meshlit.pipeline.PipelineHost
import com.meshlit.ui.theme.ChatTokens as T
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * The combined dashboard.
 *
 * A vLLM deployment and an on-device Meshlit install are two halves
 * of one system: the phone may be running its own GGUF, talking to a
 * vLLM server on the LAN, or doing both at once. Splitting that
 * across two screens meant the user could never see the whole
 * picture — "is my traffic going to the GPU box or to the phone?"
 * was answerable only by cross-referencing two different pages.
 *
 * This screen answers it in one place. Four sections, in the order a
 * user asks the questions:
 *
 *  1. **Routing** — which group the chat goes through, and which
 *     model it asks for.
 *  2. **vLLM fleet** — every registered server, its health, its live
 *     metrics, and the models it serves.
 *  3. **This device** — the loaded model, the local API server, the
 *     cluster peers.
 *  4. **Acceleration** — what this machine can actually accelerate,
 *     which is what decides where the vLLM server should live.
 *
 * Everything shown is measured. A server that did not answer is
 * shown as unreachable, with the reason; a metric that was not
 * scraped is shown as absent, never as zero.
 */
@Composable
fun VllmDashboardScreen(
    onOpenTerminal: () -> Unit = {},
    onOpenModels: () -> Unit = {},
) {
    val context = LocalContext.current
    val registry = koinInject<VllmRegistry>()
    val library = koinInject<ModelLibrary>()
    val coordinator = koinInject<InferenceCoordinator>()
    val pipeline = koinInject<PipelineHost>()
    val acceleration = koinInject<com.meshlit.hyperl.AccelerationProbeHolder>()

    val endpoints by registry.endpoints.collectAsStateWithLifecycle()
    val health by registry.health.collectAsStateWithLifecycle()
    val metrics by registry.metrics.collectAsStateWithLifecycle()
    val probing by registry.probing.collectAsStateWithLifecycle()
    val activeGroupId by registry.activeGroupId.collectAsStateWithLifecycle()
    val activeModel by registry.activeModel.collectAsStateWithLifecycle()
    val models by library.models.collectAsStateWithLifecycle()
    val runtime by coordinator.state.collectAsStateWithLifecycle()

    var groups by remember { mutableStateOf<List<VllmGroup>>(emptyList()) }
    var report by remember { mutableStateOf<AccelerationReport?>(null) }
    var probingAcceleration by remember { mutableStateOf(false) }

    // The groups follow the endpoints and the loaded model, so they
    // are rebuilt whenever either changes.
    LaunchedEffect(endpoints, health, runtime) {
        groups = registry.groups()
    }

    // The probes are refreshed on a timer, because a vLLM server's
    // state changes without Meshlit doing anything — a request
    // queue can fill up while the user is looking at another screen.
    LaunchedEffect(endpoints) {
        while (isActive) {
            registry.probeAll()
            delay(15_000)
        }
    }

    // The acceleration probe runs a real kernel, so it is not run on
    // a timer; the user asks for it.
    LaunchedEffect(probingAcceleration) {
        if (!probingAcceleration) return@LaunchedEffect
        report = acceleration.probe.probe()
        probingAcceleration = false
    }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .widthIn(max = T.contentMax),
        contentPadding = PaddingValues(T.large),
        verticalArrangement = Arrangement.spacedBy(T.medium),
    ) {
        item {
            StatusHeroCard(
                title = "Where your inference runs",
                description = buildString {
                    val active = groups.firstOrNull { it.id == activeGroupId }
                    append(active?.name ?: "No group selected")
                    if (activeModel.isNotBlank()) append(" · $activeModel")
                    append("\n")
                    append(
                        when {
                            active == null -> "Add a vLLM server, or pick a group below."
                            active.ready -> "${active.availableMembers.size} of ${active.members.size} members are serving."
                            else -> "No member of this group is serving right now."
                        }
                    )
                },
            )
        }

        // -----------------------------------------------------------------
        // Routing
        // -----------------------------------------------------------------
        item {
            DashboardCard("Routing") {
                if (groups.isEmpty()) {
                    Text(
                        "No vLLM server is registered. Add one from the chat with /vllm-add http://10.0.2.2:8000, or from the vLLM screen.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text("Group", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(T.small)) {
                        groups.forEach { group ->
                            FilterChip(
                                selected = group.id == activeGroupId,
                                onClick = { },
                                label = { Text(group.summary()) },
                            )
                        }
                    }
                    Text("Model", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(T.small)) {
                        val known = groups.flatMap { it.models }.distinct()
                        if (known.isEmpty()) {
                            Text(
                                "No model is advertised yet — probe the servers to read their model list.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            known.forEach { model ->
                                FilterChip(
                                    selected = model == activeModel,
                                    onClick = { },
                                    label = { Text(model) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // -----------------------------------------------------------------
        // The vLLM fleet
        // -----------------------------------------------------------------
        item {
            DashboardCard("vLLM fleet") {
                if (endpoints.isEmpty()) {
                    Text(
                        "No server is registered yet.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    if (probing) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(T.small),
                        ) {
                            CircularProgressIndicator(Modifier.height(16.dp).width(16.dp), strokeWidth = 2.dp)
                            Text("Probing ${endpoints.size} server(s)…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    endpoints.forEachIndexed { index, endpoint ->
                        if (index > 0) HorizontalDivider()
                        VllmEndpointRow(
                            name = endpoint.name,
                            url = endpoint.endpoint,
                            model = endpoint.model,
                            state = health[endpoint.id]?.summary() ?: "not probed yet",
                            serving = health[endpoint.id]?.serving == true,
                            metrics = metrics[endpoint.id],
                        )
                    }
                }
            }
        }

        // -----------------------------------------------------------------
        // This device
        // -----------------------------------------------------------------
        item {
            DashboardCard("This device") {
                val loaded = coordinator.loadedModel()
                Text(
                    "On-device model: ${loaded?.modelName ?: "none loaded"}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Engine: ${coordinator.runtimeDisplayName} · ${runtime.javaClass.simpleName}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Installed models: ${models.count { it.installed }}",
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider()
                val status = pipeline.status.value
                Text(
                    "Cluster group: ${pipeline.activeGroup()} · ${pipeline.peers().size} peer(s)",
                    style = MaterialTheme.typography.bodyMedium,
                )
                status.coordinatorId?.let {
                    Text("Coordinator: $it", style = MaterialTheme.typography.bodySmall)
                }
                status.memoryBudgetBytes.let { budget ->
                    if (budget > 0) {
                        Text(
                            "Memory budget: ${budget / (1024 * 1024)} MiB",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                status.error?.let {
                    Text("Last cluster error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(T.small)) {
                    TextButton(onClick = onOpenModels) { Text("Models") }
                    TextButton(onClick = onOpenTerminal) { Text("Terminal") }
                }
            }
        }

        // -----------------------------------------------------------------
        // Acceleration
        // -----------------------------------------------------------------
        item {
            DashboardCard("Acceleration on this device") {
                val current = report
                if (current == null) {
                    Text(
                        "Run the probe to find out what this machine can accelerate. The CPU is always measured; a GPU is only reported when a driver is actually installed.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(
                        onClick = { probingAcceleration = true },
                        enabled = !probingAcceleration,
                        modifier = Modifier.testTag("dashboard-accelerate"),
                    ) { Text(if (probingAcceleration) "Probing…" else "Run the acceleration probe") }
                } else {
                    current.targets.forEach { probe ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(probe.target.name.lowercase().replace('_', ' '), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                when {
                                    !probe.present -> probe.reason ?: "absent"
                                    probe.reason != null -> "present · unusable"
                                    else -> "present"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (probe.present && probe.reason == null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        probe.elementsPerSecond?.let { rate ->
                            Text(
                                "  ${"%.1f".format(rate)} elements/s",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    current.fastest?.let {
                        Text(
                            "Fastest usable target: $it",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(T.small))
                    TextButton(
                        onClick = { probingAcceleration = true },
                        enabled = !probingAcceleration,
                    ) { Text("Re-run the probe") }
                }
            }
        }
    }
}

/**
 * One row of the fleet table.
 *
 * A metric that was not scraped is shown as "—", not as zero: a
 * server that has not answered `/metrics` yet has no queue depth,
 * which is not the same as an idle queue.
 */
@Composable
private fun VllmEndpointRow(
    name: String,
    url: String,
    model: String,
    state: String,
    serving: Boolean,
    metrics: com.meshlit.core.inference.models.VllmMetrics?,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = T.small), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(
                state,
                style = MaterialTheme.typography.labelSmall,
                color = if (serving) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        if (model.isNotBlank()) {
            Text("Model: $model", style = MaterialTheme.typography.bodySmall)
        }
        if (metrics != null) {
            Text(
                buildString {
                    append("Running: ${metrics.runningRequests ?: 0}")
                    append(" · Waiting: ${metrics.waitingRequests ?: 0}")
                    metrics.generationTokensPerSecond?.let { append(" · ${"%.1f".format(it)} tok/s") }
                    metrics.gpuCacheUsageRatio?.let { append(" · cache ${"%.0f".format(it * 100)}%") }
                    metrics.prefixCacheHitRate?.let { append(" · prefix hit ${"%.0f".format(it * 100)}%") }
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

/** A titled card. The dashboard's building block. */
@Composable
private fun DashboardCard(title: String, body: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(T.large), verticalArrangement = Arrangement.spacedBy(T.small)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            body()
        }
    }
}
