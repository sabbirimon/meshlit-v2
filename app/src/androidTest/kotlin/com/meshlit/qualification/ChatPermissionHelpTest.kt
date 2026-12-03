package com.meshlit.qualification

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.meshlit.chat.ChatApprovalMode
import com.meshlit.chat.ChatController
import com.meshlit.chat.ChatState
import com.meshlit.chat.ChatOptions
import com.meshlit.chat.ChatToolGroup
import com.meshlit.ui.modern.ChatAccessControl
import com.meshlit.ui.modern.ChatOptionsDialog
import com.meshlit.ui.modern.ChatPermissionSection
import com.meshlit.ui.modern.ChatToolSwitch
import com.meshlit.ui.modern.helpText
import org.junit.Assert.assertEquals
import org.koin.core.context.GlobalContext
import org.junit.Rule
import org.junit.Test

class ChatPermissionHelpTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun touchDetailsAndDisabledToolKeepTheirOwnPermission() {
        val group = ChatToolGroup.LOCAL_SEARCH
        val model = mutableStateOf(ChatOptions(nodeTools = true))
        compose.setContent { MaterialTheme { ChatToolSwitch(group, model.value) { model.value = it } } }
        val toggle = compose.onNodeWithTag("chat-local-search-tools")
        toggle.assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText(group.helpText).assertDoesNotExist()
        val label = compose.onNodeWithText("${group.label} · 1 tool")
        label.performTouchInput { click() }
        compose.onNodeWithText(group.helpText).assertIsDisplayed()
        toggle.assertIsNotEnabled().assertIsOff()
        label.performTouchInput { click() }
        compose.onNodeWithText(group.helpText).assertDoesNotExist()
        compose.runOnIdle { assertEquals(ChatOptions(nodeTools = true), model.value) }
        assertEquals(ChatToolGroup.entries.toSet(), ChatPermissionSection.entries.flatMap { it.groups }.toSet())
        assertEquals(ChatToolGroup.entries.size, ChatPermissionSection.entries.sumOf { it.groups.size })
    }

    @Test fun sharedConversationSheetGroupsToolsAndCancelsTheDraft() {
        val controller = GlobalContext.get().get<ChatController>()
        val open = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (open.value) ChatOptionsDialog(ChatState(), controller, {}, {}) { open.value = false }
            }
        }
        val sheet = compose.onNodeWithTag("chat-settings")
        for (section in ChatPermissionSection.entries) {
            sheet.performScrollToNode(hasText(section.title))
            compose.onNodeWithText(section.title).assertIsDisplayed()
        }
        sheet.performScrollToNode(hasTestTag("chat-local-search-tools"))
        compose.onNodeWithTag("chat-local-search-tools").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("chat-settings").assertDoesNotExist()
        compose.runOnIdle { open.value = true }
        sheet.performScrollToNode(hasTestTag("chat-local-search-tools"))
        compose.onNodeWithTag("chat-local-search-tools").assertIsOff()
    }

    @Test fun composerRequiresConfirmationBeforeApprovedToolsCanRunAutomatically() {
        val options = mutableStateOf(ChatOptions(localSearchTools = true))
        compose.setContent {
            MaterialTheme {
                ChatAccessControl(options.value, true, { options.value = options.value.copy(approvalMode = it) }, {}, {})
            }
        }
        fun chooseAutopilot() {
            compose.onNodeWithTag("chat-access-indicator").performClick()
            compose.onNodeWithText("Action approval").assertIsDisplayed()
            compose.onNodeWithText(ChatApprovalMode.SELECTED_TOOLS.label).performClick()
            compose.onNodeWithText("Use selected approved tools?").assertIsDisplayed()
        }
        chooseAutopilot()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(ChatApprovalMode.ASK, options.value.approvalMode) }
        chooseAutopilot()
        compose.onNodeWithText("Use selected tools").performClick()
        compose.runOnIdle { assertEquals(ChatApprovalMode.SELECTED_TOOLS, options.value.approvalMode) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun mouseAndKeyboardExplainToolWithoutSelectingIt() {
        val group = ChatToolGroup.LOCAL_SEARCH
        val model = mutableStateOf(ChatOptions())
        lateinit var inputs: InputModeManager
        compose.setContent {
            inputs = LocalInputModeManager.current
            MaterialTheme { ChatToolSwitch(group, model.value) { model.value = it } }
        }
        val label = compose.onNodeWithText("${group.label} · 1 tool")
        label.performMouseInput { enter(center) }
        compose.onNodeWithText(group.helpText).assertIsDisplayed()
        label.performMouseInput { exit() }
        compose.onNodeWithText(group.helpText).assertDoesNotExist()
        compose.runOnIdle { inputs.requestInputMode(InputMode.Keyboard) }
        label.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText(group.helpText).assertIsDisplayed()
        val toggle = compose.onNodeWithTag("chat-local-search-tools")
        toggle.assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertEquals(ChatOptions(localSearchTools = true), model.value) }
    }
}
