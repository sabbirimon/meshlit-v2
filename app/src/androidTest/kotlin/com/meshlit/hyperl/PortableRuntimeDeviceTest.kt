package com.meshlit.hyperl

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import com.meshlit.ui.modern.PortableRecipe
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
        val recipe = mutableStateOf<PortableRecipe?>(null)
        val receipts = ArrayBlockingQueue<String>(1)
        compose.setContent {
            key(recipe.value) {
                PortableHyperLPanel(gate, recipe.value, result = { receipts.offer(it) }) {}
            }
        }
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
            throw AssertionError("WebView condition failed. Last value: $observed, page: "+js("document.readyState + ' / ' + typeof runWorkbench + ' / ' + document.getElementById('installed')?.textContent"))
        }
        until("typeof runWorkbench === 'function' && !!db && !document.getElementById('update').disabled") { it == "true" }
        js("document.getElementById('update').click()")
        until("document.getElementById('result').textContent") { "Installed and verified" in it || "Already up to date" in it }
        js("document.getElementById('run').click()")
        until("document.getElementById('result').textContent") { "Completed" in it && "[0,6,12]" in it }
        assertTrue("Signed notices must be available offline", js("document.getElementById('notices').textContent.length").toInt() > 1000)
        val program = """{"format":"hyperl/1","inputs":["x","w"],"instructions":[{"output":"p","operation":"multiply","inputs":["x","w"]},{"output":"y","operation":"relu","inputs":["p"]}],"output":"y"}"""
        compose.runOnIdle {
            recipe.value = PortableRecipe(program, """{"x":[-5,3,5],"w":[2,4,6]}""", 16L * 1024 * 1024)
        }
        compose.waitForIdle()
        compose.runOnIdle { web = compose.activity.window.decorView.allViews.filterIsInstance<WebView>().single() }
        val receipt = checkNotNull(receipts.poll(30,TimeUnit.SECONDS)) {
            "No workbench receipt. Page " + js("document.readyState + ' / ' + typeof HyperLWorkbench + ' / ' + typeof runWorkbench + ' / ' + document.getElementById('installed')?.textContent")
        }
        assertTrue(receipt, receipt.contains("SHA-256") && receipt.contains("[0,12,30]"))
        compose.runOnIdle { recipe.value = recipe.value!!.copy(budgetBytes = 1024) }
        compose.waitForIdle()
        assertTrue(checkNotNull(receipts.poll(30,TimeUnit.SECONDS)).contains("16 MiB"))

    }
    @Test fun updateAcrossKeysAndRollBackOfflineOnDevice() {
        val context = compose.activity
        val fixture = File(context.cacheDir, "portable-channel-test")
        val binary = fixture.listFiles()?.singleOrNull { it.extension == "wasm" }
        assumeTrue("Requires the staged portable binary", binary != null)
        val wasm = android.util.Base64.encodeToString(requireNotNull(binary).readBytes(), android.util.Base64.NO_WRAP)
        val html = context.assets.open("hyperl-client/runtime.html").bufferedReader().use { it.readText() }
        val testContext = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        val script = testContext.assets.open("qualification/portable-rollback.js").bufferedReader().use { it.readText() }
        val origin = "https://rollback-${java.util.UUID.randomUUID()}.meshlit.invalid/"
        val gate = OperationGate()
        compose.setContent { PortableHyperLPanel(gate) {} }
        lateinit var web: WebView
        compose.runOnIdle {
            web = context.window.decorView.allViews.filterIsInstance<WebView>().single()
            val check = "<script>" + script + "\nqualifyRollback(unbase64('" + wasm +
                "')).then(v=>document.title=v,e=>document.title='error: '+e.message);</script>"
            web.loadDataWithBaseURL(origin, html.replace("</html>", check + "</html>"), "text/html", "UTF-8", null)
        }
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 60000
            var title = ""
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                compose.runOnIdle { title = web.title.orEmpty() }
                if (title == "passed" || title.startsWith("error:")) break
                Thread.sleep(200)
            }
            org.junit.Assert.assertEquals("passed", title)
        } finally {
            compose.runOnIdle { android.webkit.WebStorage.getInstance().deleteOrigin(origin.trimEnd('/')) }
        }
    }
}
