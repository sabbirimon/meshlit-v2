package com.meshlit.sample

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.*
import com.meshlit.sdk.*
import java.util.concurrent.Executors

class SampleActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jobs = RecipeJobs(this)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        fun field(label: String) = EditText(this).apply { hint = label; isSingleLine = true; form.addView(this) }
        fun button(label: String) = Button(this).apply { text = label; form.addView(this) }
        val address = field("Worker or relay address")
        val port = field("TLS port").apply { setText("50551"); inputType = InputType.TYPE_CLASS_NUMBER }
        val pin = field("Approved certificate SHA-256")
        val token = field("Private pairing token").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        val submit = button("Run weighted ReLU")
        val recover = button("Recover saved jobs")
        val confirm = button("Acknowledge displayed receipts").apply { isEnabled = false }
        val status = TextView(this).apply { form.addView(this) }
        val acknowledgeable = mutableListOf<RecipeTicket>()
        var recoveryCursor: java.util.UUID? = null
        fun describe(ticket: RecipeTicket, result: RecipeResult): String {
            val detail = when (result) {
                is RecipeResult.Completed -> "${result.values.joinToString()}\n${result.provider}"
                is RecipeResult.Rejected -> "Worker rejected the recipe"
                is RecipeResult.Cancelled -> "Cancelled before dispatch"
                is RecipeResult.Uncertain -> "Outcome unknown. Recover again with a fresh grant."
                is RecipeResult.Unavailable -> "Worker unavailable before dispatch"
            }
            if (result is RecipeResult.Completed || result is RecipeResult.Cancelled || result is RecipeResult.Rejected)
                acknowledgeable.add(ticket)
            return "${ticket.id}\n$detail"
        }
        fun exchange(recovery: Boolean) {
            val endpoint = runCatching {
                WorkerEndpoint(address.text.toString().trim(), port.text.toString().toInt(),
                    pin.text.toString().trim(), token.text.toString().trim())
            }.getOrElse { status.text = "Check the pairing details"; return }
            acknowledgeable.clear()
            submit.isEnabled = false
            recover.isEnabled = false
            confirm.isEnabled = false
            status.text = "Contacting approved route…"
            io.submit {
                val message = runCatching {
                    if (recovery) {
                        val page = jobs.reconcile(listOf(endpoint), after = recoveryCursor)
                        val wasPaging = recoveryCursor != null
                        recoveryCursor = if (page.size == 16) page.last().ticket.id else null
                        if (page.isEmpty()) {
                            if (wasPaging) "End of saved jobs" else "No saved jobs"
                        } else page.joinToString("\n\n") { item ->
                            when (item) {
                                is TicketStatus.NoRoute -> "${item.ticket.id}\nNo approved route to the original worker"
                                is TicketStatus.Observed -> describe(item.ticket, item.result)
                            }
                        }
                    } else {
                        val peer = PairedWorker.discover(listOf(endpoint)).singleOrNull()
                            ?: return@runCatching "No eligible worker at this endpoint"
                        recoveryCursor = null
                        val ticket = jobs.prepare(peer)
                        describe(ticket, peer.submit(ticket, Recipe.WEIGHTED_RELU, listOf(
                            floatArrayOf(-1f, 2f, 3f), floatArrayOf(2f, 3f, 4f)
                        ), 1L shl 20))
                    }
                }.getOrElse { "Could not verify or reach the approved worker" }
                runOnUiThread {
                    if (!isDestroyed) {
                        status.text = message
                        submit.isEnabled = true
                        recover.isEnabled = true
                        recover.text = if (recoveryCursor == null) "Recover saved jobs" else "Recover next page"
                        confirm.isEnabled = acknowledgeable.isNotEmpty()
                    }
                }
            }
        }
        submit.setOnClickListener { exchange(false) }
        recover.setOnClickListener { exchange(true) }
        confirm.setOnClickListener {
            acknowledgeable.forEach(jobs::forget)
            acknowledgeable.clear()
            confirm.isEnabled = false
            status.text = "Displayed receipts acknowledged."
        }
        setContentView(ScrollView(this).apply { addView(form) })
    }

    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }
}
