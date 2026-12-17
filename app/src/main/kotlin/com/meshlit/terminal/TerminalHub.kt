package com.meshlit.terminal

import android.content.Context
import com.meshlit.MeshlitApplication

/**
 * The one terminal session the app has.
 *
 * The terminal used to be created inside [TerminalScreen] with
 * `remember`, which meant it lived and died with the composable:
 * leaving the screen threw the session away, and the chat control
 * surface had no way to reach it. Since the chat can now run a
 * command in the terminal (`/run ls -la`), the session has to
 * outlive the screen and be reachable from both sides.
 *
 * The hub is that shared owner. It creates the session lazily — the
 * session's constructor prints a welcome banner, and there is no
 * reason to pay for that at app start — and hands the same instance
 * to every caller.
 */
class TerminalHub(
    private val context: Context,
    private val app: MeshlitApplication,
) {
    @Volatile
    private var session: TerminalSession? = null

    /** The shared session, created on first use. */
    fun session(): TerminalSession =
        session ?: synchronized(this) {
            session ?: TerminalSession(context, app).also { session = it }
        }
}
