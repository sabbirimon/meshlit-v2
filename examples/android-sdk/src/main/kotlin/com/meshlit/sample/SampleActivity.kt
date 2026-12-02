package com.meshlit.sample

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.*
import com.meshlit.sdk.*
import java.util.concurrent.Executors

class SampleActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val form = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(24,24,24,24) }
        fun field(label:String) = EditText(this).apply { hint=label; isSingleLine=true; form.addView(this) }
        val address = field("Worker address")
        val port = field("TLS port").apply { setText("50551"); inputType=InputType.TYPE_CLASS_NUMBER }
        val pin = field("Approved certificate SHA-256")
        val token = field("Private pairing token").apply {
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false
        }
        val submit = Button(this).apply { text="Pair and run weighted ReLU"; form.addView(this) }
        val status = TextView(this).apply { form.addView(this) }
        submit.setOnClickListener {
            val endpoint = runCatching { WorkerEndpoint(address.text.toString().trim(),port.text.toString().toInt(),
                pin.text.toString().trim(),token.text.toString().trim()) }.getOrElse { status.text="Check the pairing details"; return@setOnClickListener }
            status.text="Verifying worker"; submit.isEnabled=false
            io.submit {
                val message = runCatching {
                    val worker = PairedWorker.pair(endpoint)
                    when(val result=worker.weightedRelu(floatArrayOf(-1f,2f,3f),floatArrayOf(2f,3f,4f),1L shl 20) {
                        runOnUiThread { status.text="Worker ready. Running recipe…" }; true
                    }) {
                        is RecipeResult.Completed -> "${result.values.joinToString()}\n${result.provider}"
                        is RecipeResult.Rejected -> "Worker rejected the recipe"
                        is RecipeResult.Cancelled -> "Cancelled"
                        is RecipeResult.Uncertain -> "Connection lost after dispatch. Outcome unknown."
                        is RecipeResult.Unavailable -> "Worker unavailable"
                    }
                }.getOrElse { "Could not verify or reach the approved worker" }
                runOnUiThread { if (!isDestroyed) { status.text=message; submit.isEnabled=true } }
            }
        }
        setContentView(ScrollView(this).apply { addView(form) })
    }
    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }
}
