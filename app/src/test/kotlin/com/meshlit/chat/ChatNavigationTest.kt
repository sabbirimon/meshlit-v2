package com.meshlit.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridge between the chat control surface and the workspace
 * shell.
 *
 * The point of the holder is that the shell owns the navigation: the
 * chat can *ask* for a section, and the shell decides whether to open
 * it. The holder therefore has to carry a request until the shell
 * takes it, and clear it afterwards so the same request can be made
 * twice.
 */
class ChatNavigationTest {

    @Test fun aRequestIsVisibleUntilTheShellConsumesIt() {
        val navigation = ChatNavigation()
        assertNull(navigation.pending.value)
        navigation.open(ChatNavigation.Destinations.DASHBOARD)
        assertEquals(ChatNavigation.Destinations.DASHBOARD, navigation.pending.value)
        navigation.consume()
        assertNull(navigation.pending.value)
    }

    @Test fun theSameSectionCanBeOpenedTwice() {
        val navigation = ChatNavigation()
        navigation.open(ChatNavigation.Destinations.TERMINAL)
        navigation.consume()
        navigation.open(ChatNavigation.Destinations.TERMINAL)
        assertEquals(ChatNavigation.Destinations.TERMINAL, navigation.pending.value)
    }

    @Test fun anUnknownDestinationIsRejected() {
        val navigation = ChatNavigation()
        val rejected = runCatching { navigation.open("nowhere") }
        assertTrue("an unknown destination must be refused", rejected.isFailure)
        assertNull(navigation.pending.value)
    }
}
