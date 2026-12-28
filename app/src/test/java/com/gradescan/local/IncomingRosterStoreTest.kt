package com.gradescan.local

import com.gradescan.local.data.IncomingRosterStore
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Pure checks for the WeChat / Share Excel intake path (no Android runtime calls). */
class IncomingRosterStoreTest {
    private lateinit var cacheDir: File

    @Before fun setUp() {
        cacheDir = Files.createTempDirectory("gradescan-incoming").toFile()
    }

    @After fun tearDown() {
        cacheDir.deleteRecursively()
    }

    @Test fun copyExtensionPrefersDisplayNameThenMime() {
        assertTrue(IncomingRosterStore.copyExtension("名单.xlsx", "application/vnd.ms-excel") == "xlsx")
        assertTrue(IncomingRosterStore.copyExtension("名单.XLS", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") == "xls")
        assertTrue(IncomingRosterStore.copyExtension("名单", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") == "xlsx")
        assertTrue(IncomingRosterStore.copyExtension("名单", "application/vnd.ms-excel") == "xls")
        assertTrue(IncomingRosterStore.copyExtension("名单", null) == "xlsx")
    }

    @Test fun onlyIncomingCacheFilesDirectlyInsideOwnDirectoryAreAccepted() {
        val dir = File(cacheDir, IncomingRosterStore.DIR_NAME).apply { mkdirs() }
        val good = File(dir, "incoming_abc.xlsx").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val wrongPrefix = File(dir, "roster.xlsx").apply { writeBytes(byteArrayOf(1)) }
        val outside = File(cacheDir, "incoming_outside.xlsx").apply { writeBytes(byteArrayOf(1)) }
        val nestedDir = File(dir, "nested").apply { mkdirs() }
        val nested = File(nestedDir, "incoming_nested.xlsx").apply { writeBytes(byteArrayOf(1)) }
        val corruptOrder = File(dir, "incoming_123.xlsx/../incoming_abc.xlsx")

        assertTrue(IncomingRosterStore.isOwnedCacheFile(cacheDir, good.absolutePath))
        assertFalse(IncomingRosterStore.isOwnedCacheFile(cacheDir, wrongPrefix.absolutePath))
        assertFalse(IncomingRosterStore.isOwnedCacheFile(cacheDir, outside.absolutePath))
        assertFalse(IncomingRosterStore.isOwnedCacheFile(cacheDir, nested.absolutePath))
        assertFalse(IncomingRosterStore.isOwnedCacheFile(cacheDir, File(dir, "incoming_missing.xlsx").absolutePath))
        assertFalse(IncomingRosterStore.isOwnedCacheFile(cacheDir, null))
        assertFalse(IncomingRosterStore.isOwnedCacheFile(cacheDir, ""))
        // A path that resolves to the good file is still inside our directory.
        assertTrue(IncomingRosterStore.isOwnedCacheFile(cacheDir, corruptOrder.absolutePath))
    }
}
