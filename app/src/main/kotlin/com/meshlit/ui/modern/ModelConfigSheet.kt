package com.meshlit.ui.modern

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.meshlit.core.inference.models.ConfigControl
import com.meshlit.core.inference.models.ConfigField
import com.meshlit.core.inference.models.ConfigKey
import com.meshlit.core.inference.models.ConfigValue
import com.meshlit.core.inference.models.LayeredConfig
import com.meshlit.core.inference.models.LmStudioConfigSchema
import com.meshlit.ui.theme.ChatTokens as T
import kotlin.math.roundToInt

/**
 * The per-model settings sheet.
 *
 * This is Meshlit's port of LM Studio's model configuration panel. The
 * design follows LM Studio's: every setting is rendered from the
 * schema, so the panel and the chat surface edit the same values,
 * and each value shows where it came from.
 *
 * Two ideas from LM Studio are kept because they solve real
 * problems:
 *
 *  - **The layer is visible.** A value that the user set for this
 *    model is shown as "this model's default"; a value inherited from
 *    the global layer says so. Without that, a user who changes the
 *    context for one model cannot tell why another model still shows
 *    the old value.
 *  - **Editing is per-model by default.** The panel writes to the
 *    model's own layer, so a change here does not leak into every
 *    other model.
 */
@Composable
fun ModelConfigSheet(
    modelId: String,
    config: LayeredConfig,
    modelFields: List<ConfigField>,
    machineFields: List<ConfigField>,
    onSave: (Map<ConfigKey, ConfigValue>) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val values = remember(config, modelId) {
        modelFields.associate { it.key to config.resolveOrDefault(it.key) }
    }
    var edited by remember(config, modelId) { mutableStateOf(mapOf<ConfigKey, ConfigValue>()) }

    val current: (ConfigKey) -> ConfigValue = { key ->
        edited[key] ?: values[key] ?: LmStudioConfigSchema.defaultFor(key)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Model settings") },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(T.small),
            ) {
                Text(
                    "These values apply to this model. The global defaults apply to every model that has no value of its own.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (machineFields.isNotEmpty()) {
                    Text("This device", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "These depend on the phone, so they are shared by every model.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    machineFields.forEach { field ->
                        ConfigFieldRow(
                            field = field,
                            value = current(field.key),
                            source = config.sourceLayer(field.key),
                            editable = false,
                            onChange = { edited = edited + (field.key to it) },
                        )
                    }
                }
                Text("This model", style = MaterialTheme.typography.titleSmall)
                modelFields.forEach { field ->
                    ConfigFieldRow(
                        field = field,
                        value = current(field.key),
                        source = config.sourceLayer(field.key),
                        editable = true,
                        onChange = { edited = edited + (field.key to it) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(edited) },
                enabled = edited.isNotEmpty(),
                modifier = Modifier.testTag("model-config-save"),
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onClear, modifier = Modifier.testTag("model-config-clear")) { Text("Reset to defaults") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/**
 * One setting, rendered from its schema definition.
 *
 * The renderer is generic on purpose: a new field in the schema
 * appears here without a line of change, and the chat surface edits
 * exactly the same values.
 */
@Composable
private fun ConfigFieldRow(
    field: ConfigField,
    value: ConfigValue,
    source: com.meshlit.core.inference.models.ConfigLayer?,
    editable: Boolean,
    onChange: (ConfigValue) -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag("config-field-${field.key.name}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            source?.let {
                AssistChip(
                    onClick = {},
                    enabled = false,
                    label = { Text(layerLabel(it), style = MaterialTheme.typography.labelSmall) },
                    colors = AssistChipDefaults.assistChipColors(),
                )
            }
        }
        Text(
            field.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (field.control) {
            ConfigControl.TOGGLE -> {
                val on = value.asBoolOrNull() ?: false
                Switch(on, { onChange(ConfigValue.of(!on)) }, enabled = editable)
            }
            ConfigControl.NUMBER, ConfigControl.SLIDER, ConfigControl.DECIMAL -> {
                val numeric = value.asNumberOrNull() ?: field.defaultValue.asNumberOrNull() ?: 0.0
                val lower = field.min
                val upper = field.max
                if (field.control == ConfigControl.SLIDER && lower != null && upper != null) {
                    val steps = field.step ?: 1.0
                    val count = ((upper - lower) / steps).roundToInt().coerceAtLeast(1)
                    Slider(
                        value = numeric.toFloat(),
                        onValueChange = { onChange(ConfigValue.of(it.toDouble())) },
                        valueRange = lower.toFloat()..upper.toFloat(),
                        steps = count - 1,
                        enabled = editable,
                    )
                }
                Text(
                    formatValue(field, numeric) + (field.unit?.let { " $it" } ?: ""),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            ConfigControl.SELECT -> {
                Row(horizontalArrangement = Arrangement.spacedBy(T.small)) {
                    field.options.forEach { option ->
                        FilterChip(
                            selected = value.asTextOrNull() == option,
                            onClick = { onChange(ConfigValue.of(option)) },
                            enabled = editable,
                            label = { Text(option) },
                        )
                    }
                }
            }
            ConfigControl.TEXT, ConfigControl.PARAGRAPH -> {
                var text by remember(field.key, value) { mutableStateOf(value.asTextOrNull().orEmpty()) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; onChange(ConfigValue.of(it)) },
                    enabled = editable,
                    singleLine = field.control == ConfigControl.TEXT,
                    minLines = if (field.control == ConfigControl.PARAGRAPH) 2 else 1,
                )
            }
            ConfigControl.STRING_LIST -> {
                var text by remember(field.key, value) {
                    mutableStateOf(value.asListOrNull().orEmpty().joinToString(", "))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; onChange(ConfigValue.of(splitList(it))) },
                    enabled = editable,
                    label = { Text("Comma separated") },
                    singleLine = true,
                )
            }
        }
    }
}

/** Splits a comma-separated list, dropping blank entries. */
private fun splitList(raw: String): List<String> =
    raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

/** A short name for the layer a value came from. */
private fun layerLabel(layer: com.meshlit.core.inference.models.ConfigLayer): String = when (layer) {
    com.meshlit.core.inference.models.ConfigLayer.CONVERSATION_SPECIFIC -> "This chat"
    com.meshlit.core.inference.models.ConfigLayer.PRESET -> "Preset"
    com.meshlit.core.inference.models.ConfigLayer.LOAD_OVERRIDE -> "This load"
    com.meshlit.core.inference.models.ConfigLayer.USER_MODEL_DEFAULT -> "This model"
    com.meshlit.core.inference.models.ConfigLayer.MODEL_DEFAULT -> "Model default"
    com.meshlit.core.inference.models.ConfigLayer.GLOBAL_DEFAULT -> "Global"
}

/** Formats a numeric value without a trailing ".0". */
private fun formatValue(field: ConfigField, numeric: Double): String = when (field.control) {
    ConfigControl.NUMBER, ConfigControl.SLIDER ->
        if (numeric == numeric.toLong().toDouble()) numeric.toLong().toString() else numeric.toString()
    else -> "%.3f".format(numeric).trimEnd('0').trimEnd('.')
}
