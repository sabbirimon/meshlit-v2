package com.meshlit.core.inference.models

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ModelSessionIdentityTest {
    @Test fun replacingSourcePreservesLoadedModelIdentity() = runBlocking {
        val work = Files.createTempDirectory("meshlit-session").toFile()
        try {
            val original = File(work, "selected.gguf")
            val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .put("GGUF".toByteArray()).putInt(3).putLong(1).putLong(1).array()
            original.writeBytes(header + 1.toByte())
            val slot = File(work, "private-session")
            val (first, mapped) = ModelFiles.installForSdk(original, slot)
            original.writeBytes(header + 2.toByte())
            val (second, newer) = ModelFiles.installForSdk(original, slot)
            assertNotEquals(first, second)
            assertEquals(first, "local-" + ModelFiles.sha256(mapped))
            assertEquals(second, "local-" + ModelFiles.sha256(newer))
        } finally { work.deleteRecursively() }
    }
}
