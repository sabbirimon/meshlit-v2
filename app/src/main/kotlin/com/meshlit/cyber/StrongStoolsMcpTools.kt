package com.meshlit.cyber

import com.meshlit.core.common.control.ManagedFeature
import com.meshlit.core.common.control.OperationGate
import com.meshlit.core.mcp.*
import com.meshlit.workspace.*
import kotlinx.serialization.json.*

/**
 * The StrongStools capabilities a local model may use.
 *
 * The local model reads the catalogue and prepares an analysis brief; it does
 * not get a scanner, an attacker or an execution grant. The tools only ever
 * work from material the operator supplied, and the tools that reason about a
 * named target require the operator's recorded scope.
 *
 * The ARTEX companion is reachable here too, but only when the operator has
 * signed in to their own ARTEX instance. Without that session the tool
 * reports that ARTEX is unavailable — it never invents a task list.
 */
class StrongStoolsMcpTools(
    private val gate: OperationGate,
    private val scopes: StrongStoolScopeStore,
    private val artex: () -> com.meshlit.artex.ArtexCompanion?,
) {
    fun specs(): List<McpToolSpec> = listOf(
        McpToolSpec(
            "strong_stools_list",
            "List the defensive StrongStools catalogue. Each tool analyses material the operator supplies; none scans, probes or attacks a target.",
            objectSchema(emptyMap()),
        ) {
            gate.run(ManagedFeature.CYBER, true) {
                McpToolResult.Json(buildJsonObject {
                    put("execution", false)
                    put("scope_required_tools", JsonArray(StrongStools.scopeRequired.map { JsonPrimitive(it) }))
                    put("tools", buildJsonArray {
                        StrongStools.all.forEach { tool ->
                            add(buildJsonObject {
                                put("id", tool.id)
                                put("title", tool.title)
                                put("purpose", tool.purpose)
                                put("input_kind", tool.inputKind.name.lowercase())
                                put("steps", buildJsonArray { tool.steps.forEach { add(JsonPrimitive(it)) } })
                            })
                        }
                    })
                })
            }
        },
        McpToolSpec(
            "strong_stool_prepare",
            "Prepare a StrongStools analysis brief for the supplied material. The tool does not run a model; it returns the brief to follow. Use the returned brief to produce the analysis yourself: do not repeat the brief back as your answer.",
            objectSchema(
                mapOf(
                    "tool" to stringProp("StrongStools tool id", StrongStools.all.map { it.id }),
                    "material" to stringProp("Evidence, notes, configuration or logs the operator supplied"),
                    "target" to stringProp("The target the operator has recorded as approved, if any"),
                ),
                listOf("tool", "material"),
            ),
        ) { args ->
            gate.run(ManagedFeature.CYBER, true) {
                val obj = args as? JsonObject
                val toolId = obj?.get("tool")?.jsonPrimitive?.contentOrNull.orEmpty()
                val material = obj?.get("material")?.jsonPrimitive?.contentOrNull.orEmpty()
                val target = obj?.get("target")?.jsonPrimitive?.contentOrNull.orEmpty()
                val tool = StrongStools.find(toolId)
                    ?: return@run McpToolResult.Error(
                        McpToolResult.ErrorCode.INVALID_ARGS,
                        "Unknown StrongStools tool. Call strong_stools_list for the catalogue.",
                    )
                val scope = if (target.isBlank()) null else scopes.find(target)
                val blocked = strongStoolScopeRequirement(tool, scope)
                if (blocked != null) {
                    return@run McpToolResult.Error(McpToolResult.ErrorCode.PERMISSION_DENIED, blocked)
                }
                val unavailable = strongStoolRunDecision(tool, scope, material, StrongStoolModelSource.LOCAL)
                if (unavailable != null) {
                    val reason = when (unavailable) {
                        is StrongStoolOutcome.Unavailable -> unavailable.reason
                        is StrongStoolOutcome.Blocked -> unavailable.reason
                        is StrongStoolOutcome.Analyzed -> ""
                    }
                    return@run McpToolResult.Error(McpToolResult.ErrorCode.INVALID_ARGS, reason)
                }
                val prompt = StrongStoolPrompt(tool, scope, material, StrongStoolModelSource.LOCAL)
                McpToolResult.Json(buildJsonObject {
                    put("tool", tool.id)
                    put("scope_recorded", scope?.recorded ?: false)
                    put("scope_target", scope?.target.orEmpty())
                    put("next_action", "Perform the analysis now and answer with it. Do not restate this brief.")
                    put("system_instruction", prompt.systemInstruction())
                    put("user_turn", prompt.userTurn())
                    put("reviewed_source", StrongStools.reviewedSource)
                })
            }
        },
        McpToolSpec(
            "strong_stool_scope_record",
            "Record the operator's approval for one target. This is the operator's own statement that they are authorised to test it; Meshlit does not verify the claim.",
            objectSchema(
                mapOf(
                    "target" to stringProp("The target the operator is authorised to test"),
                    "authorization" to stringProp("The operator's own words describing the basis for their authorisation"),
                ),
                listOf("target", "authorization"),
            ),
        ) { args ->
            gate.run(ManagedFeature.CYBER, true) {
                val obj = args as? JsonObject
                val target = obj?.get("target")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val authorization = obj?.get("authorization")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (target.isBlank() || authorization.isBlank()) {
                    return@run McpToolResult.Error(
                        McpToolResult.ErrorCode.INVALID_ARGS,
                        "Both the target and the basis for the authorisation are required.",
                    )
                }
                val scope = runCatching {
                    StrongStoolScope("scope-${System.currentTimeMillis()}", target, authorization, today())
                }.getOrElse {
                    return@run McpToolResult.Error(McpToolResult.ErrorCode.INVALID_ARGS, it.message ?: "The scope record was rejected.")
                }
                scopes.record(scope)
                McpToolResult.Json(buildJsonObject {
                    put("recorded", true)
                    put("target", scope.target)
                    put("verified", false)
                    put("note", "This is the operator's statement, not a verified fact.")
                })
            }
        },
        McpToolSpec(
            "artex_tasks",
            "List the tasks on the operator's own ARTEX instance. Requires a signed-in ARTEX session; the tool reports that ARTEX is unavailable when there is none.",
            objectSchema(emptyMap()),
        ) {
            gate.run(ManagedFeature.CYBER, true) {
                val companion = artex()
                    ?: return@run McpToolResult.Error(
                        McpToolResult.ErrorCode.NOT_FOUND,
                        "ARTEX is not connected. Open StrongStools and sign in to your ARTEX instance first.",
                    )
                val result = runCatching { companion.tasks() }.getOrElse { error ->
                    return@run McpToolResult.Error(McpToolResult.ErrorCode.PERMISSION_DENIED, error.message ?: "ARTEX could not be reached.")
                }
                McpToolResult.Json(buildJsonObject {
                    put("active_task_id", result.activeTaskId)
                    put("tasks", buildJsonArray {
                        result.tasks.forEach { task ->
                            add(buildJsonObject {
                                put("id", task.id)
                                put("name", task.name)
                                put("status", task.status)
                                put("findings", task.findings)
                            })
                        }
                    })
                })
            }
        },
        McpToolSpec(
            "artex_send",
            "Send a message to the ARTEX agent on the operator's own ARTEX instance. Requires a signed-in ARTEX session.",
            objectSchema(
                mapOf("message" to stringProp("The message to send to the ARTEX agent")),
                listOf("message"),
            ),
        ) { args ->
            gate.run(ManagedFeature.CYBER, true) {
                val companion = artex()
                    ?: return@run McpToolResult.Error(
                        McpToolResult.ErrorCode.NOT_FOUND,
                        "ARTEX is not connected. Open StrongStools and sign in to your ARTEX instance first.",
                    )
                val message = (args as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (message.isEmpty()) {
                    return@run McpToolResult.Error(McpToolResult.ErrorCode.INVALID_ARGS, "Give a message to send to the ARTEX agent.")
                }
                val reply = runCatching { companion.send(message) }.getOrElse { error ->
                    return@run McpToolResult.Error(McpToolResult.ErrorCode.PERMISSION_DENIED, error.message ?: "ARTEX could not be reached.")
                }
                McpToolResult.Json(buildJsonObject {
                    put("answered", reply.answered)
                    put("mode", reply.mode)
                    put("status", reply.status)
                    put("reply", reply.reply ?: "")
                    if (!reply.answered) {
                        put("note", "ARTEX accepted the message and its agent is working on it. This is not an answer yet.")
                    }
                })
            }
        },
    )

    private fun today(): String = java.time.LocalDate.now().toString()
}
