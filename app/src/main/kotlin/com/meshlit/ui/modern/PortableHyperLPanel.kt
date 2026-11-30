package com.meshlit.ui.modern

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.meshlit.core.common.control.ManagedFeature
import com.meshlit.core.common.control.OperationGate
import com.meshlit.core.inference.CpuWorkGate
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val MANAGER_ORIGIN = "https://hyperl-client.meshlit.invalid/"

internal data class PortableRecipe(val program: String, val inputs: String, val budgetBytes: Long)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PortableHyperLPanel(gate: OperationGate, recipe: PortableRecipe? = null,
                                result: (String) -> Unit = {}, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val webDispatcher = remember { Handler(Looper.getMainLooper()).asCoroutineDispatcher() }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize()) {
        if (recipe != null) Text("Running the selected recipe on the installed HyperL runtime…")
        TextButton(onClick = close) { Text(if (recipe == null) "Back to HyperL" else "Stop") }
        AndroidView(modifier = if (recipe == null) Modifier.fillMaxSize() else Modifier.size(1.dp), factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                var dispatched = false
                if (recipe != null) {
                    addJavascriptInterface(object {
                        @JavascriptInterface fun complete(message: String) {
                            scope.launch(webDispatcher) { result(message.take(8192)) }
                        }
                    }, "HyperLWorkbench")
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        if (recipe != null && !dispatched) {
                            dispatched = true
                            view.evaluateJavascript("runWorkbench(" + JSONObject.quote(recipe.program) + "," +
                                JSONObject.quote(recipe.inputs) + "," + recipe.budgetBytes + ")", null)
                        }
                    }
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                }
                // This app-owned, non-navigable page has no frames or remote scripts.
                // The bridge exposes only admission/release of one local CPU slot.
                val web = this
                addJavascriptInterface(object {
                    private var held: Pair<Int, CompletableDeferred<Unit>>? = null

                    @JavascriptInterface fun acquire(id: Int) {
                        scope.launch(webDispatcher) {
                            if (id < 1 || held != null) {
                                web.evaluateJavascript("cpuDecision($id,false)",null)
                                return@launch
                            }
                            val done = CompletableDeferred<Unit>()
                            held = id to done
                            var granted = false
                            try {
                                gate.run(ManagedFeature.HYPERL) {
                                    withTimeout(15000) {
                                        CpuWorkGate.run("HyperL portable") {
                                            granted = true
                                            web.evaluateJavascript("cpuDecision($id,true)",null)
                                            done.await()
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                if (granted) close() else web.evaluateJavascript("cpuDecision($id,false)",null)
                            } finally { if (held?.second === done) held = null }
                        }
                    }

                    @JavascriptInterface fun release(id: Int) {
                        scope.launch(webDispatcher) { held?.takeIf { it.first == id }?.second?.complete(Unit) }
                    }
                }, "HyperLAdmission")
                val html = context.assets.open("hyperl-client/runtime.html").bufferedReader().use { it.readText() }
                loadDataWithBaseURL(MANAGER_ORIGIN, html, "text/html", "UTF-8", null)
            }
        }, onRelease = { it.removeJavascriptInterface("HyperLWorkbench"); it.removeJavascriptInterface("HyperLAdmission"); it.stopLoading(); it.destroy() }, update = {})
    }
}
