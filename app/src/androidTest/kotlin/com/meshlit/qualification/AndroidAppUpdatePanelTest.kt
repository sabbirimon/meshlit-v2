package com.meshlit.qualification

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.meshlit.chat.ChatOptions
import com.meshlit.ui.modern.ChatAccessControl
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

class AndroidAppUpdatePanelTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private fun openFromComposer() {
        compose.onNodeWithTag("chat-access-indicator").performClick()
        compose.onNodeWithText("Meshlit app updates").performClick()
        compose.onNodeWithText("Application updates").assertIsDisplayed()
    }
    @Test fun composerOpensUpdatesAndKeepsAutomaticChoice() {
        val prefs=compose.activity.getSharedPreferences("android-app-updates",Context.MODE_PRIVATE)
        val original=prefs.getBoolean("automatic",false)
        try {
            compose.setContent { MaterialTheme { ChatAccessControl(ChatOptions(),true,{},{},{}) } }
            openFromComposer()
            val toggle=compose.onNodeWithContentDescription("Check daily while Meshlit is open")
            toggle.performClick()
            compose.runOnIdle { assertEquals(!original,prefs.getBoolean("automatic",false)) }
            compose.onNodeWithText("Close").performClick()
            openFromComposer()
            if(original) toggle.assertIsOff() else toggle.assertIsOn()
            compose.onNodeWithText("Open Android installer").assertDoesNotExist()
        } finally { prefs.edit().putBoolean("automatic",original).commit() }
    }

    @Test fun manualCheckReadsPublicReleaseMetadata() {
        val arguments=InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("liveReleaseCheck")=="true")
        val savedProxy=ProxySelector.getDefault()
        // Optional USB lab transport for a phone without DNS. TLS still terminates
        // at GitHub, and this selection is local to this instrumentation process.
        val port=arguments.getString("releaseCheckLoopbackProxy")?.toInt()
        if (port!=null) {
            require(port in 1024..65535)
            val local=Proxy(Proxy.Type.HTTP,InetSocketAddress("127.0.0.1",port))
            ProxySelector.setDefault(object:ProxySelector() {
                override fun select(uri:URI):List<Proxy> =
                    if (uri.scheme=="https" && uri.host=="api.github.com") listOf(local)
                    else savedProxy?.select(uri) ?: listOf(Proxy.NO_PROXY)
                override fun connectFailed(uri:URI,address:SocketAddress,error:IOException) {
                    savedProxy?.connectFailed(uri,address,error)
                }
            })
        }
        try {
            compose.setContent { MaterialTheme { ChatAccessControl(ChatOptions(),true,{},{},{}) } }
            openFromComposer()
            compose.onNodeWithText("Check for updates").performClick()
            compose.waitUntil(90_000){compose.onAllNodesWithText("Check again").fetchSemanticsNodes().isNotEmpty()}
            assertTrue(compose.onAllNodesWithText("SHA-256 ",substring=true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("No matching Android APK",substring=true).fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithText("Open Android installer").assertDoesNotExist()
        } finally {
            if(port!=null) ProxySelector.setDefault(savedProxy)
        }
    }
}
