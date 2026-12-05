package com.meshlit.desktop

import com.meshlit.workspace.StrongStoolScope
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class StrongStoolScopeStoreTest {
    private fun store(): Pair<StrongStoolScopeStore, Path> {
        val directory = Files.createTempDirectory("strongstools-scope-${UUID.randomUUID()}")
        return StrongStoolScopeStore(directory) to directory
    }

    @Test fun anAbsentRecordLoadsAsEmpty() {
        val (store, _) = store()
        assertTrue(store.load().isEmpty())
    }

    @Test fun scopesRoundTripThroughTheFile() {
        val (store, _) = store()
        val scope = StrongStoolScope("scope-1", "shop.example", "Signed engagement letter", "2026-12-05")
        store.save(listOf(scope))
        assertEquals(listOf(scope), store.load())
    }

    @Test fun duplicateIdsAreRejected() {
        val (store, _) = store()
        val first = StrongStoolScope("scope-1", "shop.example", "First letter", "2026-12-05")
        val second = StrongStoolScope("scope-1", "other.example", "Second letter", "2026-12-05")
        assertThrows(IllegalArgumentException::class.java) { store.save(listOf(first, second)) }
    }

    @Test fun tooManyScopesAreRejected() {
        val (store, _) = store()
        val many = (1..65).map { StrongStoolScope("scope-$it", "host-$it", "Signed letter", "2026-12-05") }
        assertThrows(IllegalArgumentException::class.java) { store.save(many) }
    }

    @Test fun theFileIsWrittenWithOwnerOnlyPermissions() {
        val (store, directory) = store()
        store.save(listOf(StrongStoolScope("scope-1", "shop.example", "Signed engagement letter", "2026-12-05")))
        val file = directory.resolve("strongstools-scopes.json")
        assertTrue(Files.exists(file))
        val view = Files.getFileAttributeView(file, java.nio.file.attribute.PosixFileAttributeView::class.java)
        if (view != null) {
            val permissions = view.readAttributes().permissions()
            assertFalse(permissions.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ))
            assertFalse(permissions.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ))
        }
    }
}
