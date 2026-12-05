package com.meshlit.ui.modern

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.meshlit.core.inference.models.ChatControlParser

/**
 * The row of control shortcuts shown above the composer.
 *
 * The chat composer is the primary control surface for Meshlit, so
 * the commands have to be discoverable from the composer itself.
 * The chips fill the draft with the command so the user can see and
 * edit it before sending — a control that silently acted on a tap
 * would be a control the user cannot verify.
 */
@Composable
fun ChatControlCommandBar(
    enabled: Boolean,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val commands = ChatControlParser.COMMANDS
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        commands.forEach { command ->
            AssistChip(
                onClick = { onPick(command.name) },
                enabled = enabled,
                modifier = Modifier.testTag("chat-command-${command.name.removePrefix("/")}"),
                label = { Text(command.name, style = MaterialTheme.typography.labelSmall) },
                colors = AssistChipDefaults.assistChipColors(
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}
