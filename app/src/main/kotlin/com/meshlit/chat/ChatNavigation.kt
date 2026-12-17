package com.meshlit.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The bridge between the chat control surface and the workspace
 * shell.
 *
 * The chat composer can ask for a section — the dashboard, the
 * terminal — but the shell owns the navigation. A small observable
 * holder lets the two talk without the control surface depending on
 * the navigation code, and without the shell depending on the chat.
 *
 * The shell listens for [pending] and switches to it; the control
 * surface sets it and gets the real outcome back.
 */
class ChatNavigation {
    private val _pending = MutableStateFlow<String?>(null)

    /**
     * The section the shell should open.
     *
     * It is cleared once the shell has consumed it, so the same
     * request can be made twice.
     */
    val pending: StateFlow<String?> = _pending.asStateFlow()

    /** The sections the chat can open. */
    object Destinations {
        const val DASHBOARD = "dashboard"
        const val TERMINAL = "terminal"
    }

    /** Asks the shell to open a section. */
    fun open(destination: String) {
        require(destination in setOf(Destinations.DASHBOARD, Destinations.TERMINAL)) { "Unknown destination: $destination" }
        _pending.value = destination
    }

    /** Called by the shell once it has opened the section. */
    fun consume() {
        _pending.value = null
    }
}
