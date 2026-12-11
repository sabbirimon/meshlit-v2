package com.meshlit.ui.modern

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.meshlit.chat.ChatOptions
import com.meshlit.chat.ChatToolGroup

internal enum class ChatPermissionSection(val title: String, val groups: List<ChatToolGroup>) {
    SAVED("Saved information", listOf(ChatToolGroup.LOCAL_SEARCH, ChatToolGroup.MEMORY)),
    INTERNET("Internet access", listOf(ChatToolGroup.WEB)),
    DEVICE("On this phone", listOf(ChatToolGroup.PHONE, ChatToolGroup.CRYPTO, ChatToolGroup.STRONGSTOOLS)),
    DELEGATED("Agents and connected devices", listOf(ChatToolGroup.CONNECTIONS, ChatToolGroup.TEAMS,
        ChatToolGroup.REMOTE, ChatToolGroup.PEER, ChatToolGroup.NODE))
}

internal val ChatToolGroup.helpText: String
    get() = when (this) {
        ChatToolGroup.LOCAL_SEARCH -> "Searches saved app content on this phone. Enable agent access to local content in Search settings."
        ChatToolGroup.MEMORY -> "Reads or edits saved facts and memory settings. Allow agent management in Memory and personality. Recall applies to on-device chat."
        ChatToolGroup.WEB -> "Sends queries to the provider in Search settings. Enable web search and agent access there. Brave requires a saved key. Reading full pages sends approved domains to your configured HTTPS crawler."
        ChatToolGroup.PHONE -> "Acts in approved Android apps through Accessibility. Set autonomy and allowed apps in Phone agent and autonomy. Android asks you to confirm installs, removals and permission changes."
        ChatToolGroup.CRYPTO -> "Runs local operations with your saved cryptography agent grant. The model and saved chat can see supplied keys and results. Keep credentials in the vault."
        ChatToolGroup.CONNECTIONS -> "Lists saved devices and opted-in discovery results. Contact checks require Connection assistance in Devices and approval for the exact source. Pair a new identity yourself."
        ChatToolGroup.TEAMS -> "Starts, inspects, pauses or stops bounded text teams. Configure a team and allow Models delegation first."
        ChatToolGroup.REMOTE -> "Issues approved commands to saved SSH nodes. Each node needs a pinned fingerprint, an allowed action and SSH delegation."
        ChatToolGroup.PEER -> "Exchanges chat or scoped commands with a manually paired foreground peer. Enable P2P and agent access. The receiver approves its command scopes."
        ChatToolGroup.NODE -> "Uses saved node actions, security references and a configured guest. Node keys, hosts and VM agent access each need their own grant. This group uses all ten tool slots."
        ChatToolGroup.STRONGSTOOLS -> "Reads the defensive StrongStools catalogue and prepares an analysis brief from material you supply. It never scans, probes or attacks a target. Tools that reason about a named target need a recorded scope in Strong Stools."
    }

@Composable internal fun ChatSettingsHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary)
}

/** Help and the actual permission are separate focusable actions, including for disabled settings. */
@Composable internal fun ChatSettingHelp(
    label: String,
    details: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    trailing: @Composable () -> Unit = {}
) {
    var pinned by rememberSaveable(label) { mutableStateOf(false) }
    val hover = remember { MutableInteractionSource() }
    val trigger = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val focused by trigger.collectIsFocusedAsState()
    Column(modifier.fillMaxWidth().hoverable(hover)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(interactionSource = trigger, indication = LocalIndication.current,
                    role = Role.Button, onClickLabel = "Toggle details", onClick = { pinned = !pinned })
                .semantics { stateDescription = if (pinned || hovered || focused) "Details shown" else "Details hidden" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary)
            }
            trailing()
        }
        if (pinned || hovered || focused) {
            Text(details, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall)
        }
        supportingText?.let { Text(it, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable internal fun ChatToolSwitch(group: ChatToolGroup, options: ChatOptions,
    label: String = group.label, onChange: (ChatOptions) -> Unit) {
    val reason = group.unavailableReason(options, com.meshlit.BuildConfig.PLAY_REVIEW)
    val tag = if (group == ChatToolGroup.LOCAL_SEARCH) "chat-local-search-tools" else "chat-tool-${group.name.lowercase()}"
    val slots = if (group.count == 1) "1 tool" else "${group.count} tools"
    ChatSettingHelp("$label · $slots", group.helpText, supportingText = reason) {
        Switch(group.selected(options), { onChange(group.update(options, it, com.meshlit.BuildConfig.PLAY_REVIEW)) },
            enabled = reason == null, modifier = Modifier.testTag(tag).semantics { contentDescription = label })
    }
}
