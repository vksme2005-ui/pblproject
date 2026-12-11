package com.twinview.app.imaging

import com.twinview.app.imaging.android.CaptureStore
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStoreSessionTest {
    @Test fun explicitSessionsRemainIsolatedAndOpeningOneDoesNotSelectThePreviousCurrentSession() {
        val root = Files.createTempDirectory("twinview-captures").toFile()
        try {
            val store = CaptureStore(root)
            val first = store.newSession()
            val second = store.openSession(UUID.randomUUID().toString())

            assertNotEquals(first, second)
            assertEquals(first, store.currentSessionId())
            assertTrue(store.listCaptures(first).isEmpty())
            assertTrue(store.listCaptures(second).isEmpty())
            assertTrue(store.captureDir(first, "capture").parentFile != store.captureDir(second, "capture").parentFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun sessionDirectoryRejectsNonUuidInput() {
        val root = Files.createTempDirectory("twinview-captures-invalid").toFile()
        try {
            val threw = runCatching { CaptureStore(root).openSession("../../other") }.isFailure
            assertTrue(threw)
            assertTrue(root.listFiles().orEmpty().none { it.name == "other" })
        } finally {
            root.deleteRecursively()
        }
    }
}
