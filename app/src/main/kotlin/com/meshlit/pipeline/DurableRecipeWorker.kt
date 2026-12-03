package com.meshlit.pipeline

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.meshlit.core.common.control.ManagedFeature
import com.meshlit.core.common.control.OperationGate
import com.meshlit.core.hyperl.HyperLCodec
import com.meshlit.core.hyperl.HyperLLibrary
import com.meshlit.hyperl.HyperLWorkbenchController
import com.meshlit.sdk.Recipe
import java.io.*
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString

/** A committed claim precedes execution. A committed receipt precedes acknowledgment. */
internal class DurableRecipeWorker(private val context: Context, private val gate: OperationGate) {
    private val controller = HyperLWorkbenchController(gate)
    private class Journal(context: Context) : SQLiteOpenHelper(context,
        File(context.noBackupFilesDir,"recipe-jobs.db").absolutePath, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE jobs(id TEXT PRIMARY KEY, request TEXT NOT NULL, identity TEXT NOT NULL, receipt BLOB)")
        }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = error("Unknown journal version")
    }
    private fun frame(block: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(block)
        return bytes.toByteArray()
    }
    fun serve(socket: Socket, identity: () -> Pair<String,String?>) {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        fun allowed() { gate.requireAllowed(ManagedFeature.CLUSTER); gate.requireAllowed(ManagedFeature.HYPERL) }
        fun status(s: String) = frame { writeUTF(s) }
        val action = input.readUTF()
        require(action == "SUBMIT" || action == "LOOKUP")
        val id = input.readUTF()
        require(UUID.fromString(id).toString() == id)
        val node = input.readUTF()
        val digest = input.readUTF()
        val owner = "$node:$digest"
        fun authorize() { allowed(); require(identity() == (node to digest)) }
        authorize()
        Journal(context).use { journal ->
            val db = journal.writableDatabase
            fun stored(request: String?): ByteArray? = db.rawQuery(
                "SELECT identity, request, receipt FROM jobs WHERE id=?",arrayOf(id)).use { c ->
                when {
                    !c.moveToFirst() -> null
                    c.getString(0) != owner || request != null && c.getString(1) != request -> status("CONFLICT")
                    c.isNull(2) -> status("UNCERTAIN")
                    else -> c.getBlob(2)
                }
            }
            if (action == "LOOKUP") {
                output.write(stored(null) ?: status("UNCERTAIN")); output.flush()
                return
            }
            val recipe = Recipe.valueOf(input.readUTF())
            val budget = input.readLong()
            val count = input.readUnsignedShort()
            require(budget in 1..(16L shl 20) && count in 1..256)
            val vectors = recipe.inputs.associateWith {
                FloatArray(count) { input.readFloat().also { require(it.isFinite()) } }
            }
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(frame {
                writeUTF(recipe.name); writeLong(budget); writeShort(count)
                vectors.values.forEach { vector -> vector.forEach(::writeFloat) }
            }).joinToString("") { "%02x".format(it) }
            output.writeUTF("READY"); output.flush()
            val decision = input.readUTF()
            require(decision == "CANCEL" || decision == "RUN")
            authorize()
            db.beginTransaction()
            val previous = try {
                val found = stored(fingerprint)
                if (found == null) {
                    val records = android.database.DatabaseUtils.queryNumEntries(db,"jobs")
                    if (records >= 65536) { output.write(status("FAILED")); output.flush(); return }
                    db.insertOrThrow("jobs",null,ContentValues().apply {
                        put("id",id); put("request",fingerprint); put("identity",owner)
                        if (decision == "CANCEL") put("receipt",status("CANCELLED"))
                    })
                }
                db.setTransactionSuccessful()
                found
            } finally { db.endTransaction() }
            val receipt = previous ?: if (decision == "CANCEL") status("CANCELLED") else {
                val result = try {
                    authorize()
                    val program = HyperLCodec.json.encodeToString(HyperLLibrary.recipe(recipe.name.lowercase()).program)
                    val values = HyperLCodec.json.encodeToString(vectors)
                    val computed = runBlocking { gate.run(ManagedFeature.CLUSTER) { controller.execute(program,values,budget) } }
                    check(computed.values.size == if(recipe.scalar) 1 else count)
                    frame {
                        writeUTF("COMPLETED"); writeUTF(computed.backend); writeLong(computed.plan.estimatedBytes)
                        writeShort(computed.values.size); computed.values.forEach(::writeFloat)
                    }
                } catch (e: Exception) { status("FAILED") }
                check(db.update("jobs",ContentValues().apply { put("receipt",result) },"id=?",arrayOf(id)) == 1)
                result
            }
            output.write(receipt); output.flush()
        }
    }
}
