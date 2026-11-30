package com.meshlit.hyperl

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.allViews
import com.meshlit.core.common.control.OperationGate
import com.meshlit.ui.modern.PortableHyperLPanel
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class PortableRuntimeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun installSignedLocalCandidateAndExecuteThroughPanel() {
        val fixture = File(compose.activity.cacheDir, "portable-channel-test")
        assumeTrue("Requires a staged signed release in the test profile", File(fixture, "stable.json").isFile)
        val gate = OperationGate()
        compose.setContent { PortableHyperLPanel(gate) {} }
        lateinit var web: WebView
        compose.runOnIdle {
            web = compose.activity.window.decorView.allViews.filterIsInstance<WebView>().single()
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val prefix = "https://raw.githubusercontent.com/sabbirimon/hyperl-releases/main/"
                    val url = request.url.toString()
                    if (!url.startsWith(prefix)) return super.shouldInterceptRequest(view, request)
                    val name = url.removePrefix(prefix)
                    require(name.matches(Regex("stable[.]json|[a-f0-9]{64}[.](wasm|txt)")))
                    return WebResourceResponse("application/octet-stream", null, 200, "OK",
                        mapOf("Access-Control-Allow-Origin" to "*"), File(fixture,name).inputStream())
                }
            }
        }
        fun js(script: String): String {
            val response = ArrayBlockingQueue<String>(1)
            compose.activity.runOnUiThread { web.evaluateJavascript(script) { response.offer(it ?: "null") } }
            return checkNotNull(response.poll(5,TimeUnit.SECONDS))
        }
        fun until(script: String, condition: (String) -> Boolean) {
            var observed = ""
            val deadline = android.os.SystemClock.elapsedRealtime() + 30000
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                observed = js(script)
                if (condition(observed)) return
                Thread.sleep(100)
            }
            throw AssertionError("WebView condition failed. Last value: $observed")
        }
        until("document.getElementById('update')?.disabled") { it == "false" }
        js("document.getElementById('update').click()")
        until("document.getElementById('result').textContent") { "Installed and verified" in it || "Already up to date" in it }
        js("document.getElementById('run').click()")
        until("document.getElementById('result').textContent") { "Completed" in it && "[0,6,12]" in it }
        assertTrue("Signed notices must be available offline", js("document.getElementById('notices').textContent.length").toInt() > 1000)
    }
}
