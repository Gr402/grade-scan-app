package com.gradescan.local

import com.gradescan.local.data.SourceWorkbookStore
import com.gradescan.local.excel.WorkbookReader
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** App-private backup of the exact indexed workbook bytes that is embedded in each export ZIP. */
class SourceWorkbookStoreTest {
    private lateinit var filesDir: File

    @Before fun setUp() {
        filesDir = Files.createTempDirectory("gradescan-source-store").toFile()
    }

    @After fun tearDown() {
        filesDir.deleteRecursively()
    }

    @Test fun extensionAndZipEntryNames() {
        assertEquals("xls", SourceWorkbookStore.extensionFor("XLS"))
        assertEquals("xls", SourceWorkbookStore.extensionFor("xls"))
        assertEquals("xlsx", SourceWorkbookStore.extensionFor("XLSX"))
        assertEquals("xlsx", SourceWorkbookStore.extensionFor("unknown"))
        assertEquals("source_workbook.xls", SourceWorkbookStore.exportEntryName("XLS"))
        assertEquals("source_workbook.xlsx", SourceWorkbookStore.exportEntryName("XLSX"))
    }

    @Test fun savedCopyRoundTripsOnlyWhenShaMatches() {
        val bytes = "PK\u0003\u0004fake-source-workbook-bytes".toByteArray()
        val sha = WorkbookReader.sha256(bytes)
        assertTrue(SourceWorkbookStore.save(filesDir, "wb-1", "XLSX", bytes))
        val stored = SourceWorkbookStore.fileFor(filesDir, "wb-1", "XLSX")
        assertTrue(stored.isFile)
        assertEquals("wb-1.xlsx", stored.name)
        assertArrayEquals(bytes, SourceWorkbookStore.loadVerified(filesDir, "wb-1", "XLSX", sha))
        // A copy whose bytes no longer match the indexed SHA-256 is never exported.
        assertNull(SourceWorkbookStore.loadVerified(filesDir, "wb-1", "XLSX", "0".repeat(64)))
        assertFalse(SourceWorkbookStore.save(filesDir, "wb-empty", "XLSX", ByteArray(0)))
        assertNull(SourceWorkbookStore.loadVerified(filesDir, "wb-missing", "XLS", sha))
        assertNull(SourceWorkbookStore.loadVerified(null, "wb-1", "XLSX", sha))
    }

    @Test fun tamperedStoredFileIsRejected() {
        val bytes = "original-bytes".toByteArray()
        val sha = WorkbookReader.sha256(bytes)
        assertTrue(SourceWorkbookStore.save(filesDir, "wb-2", "XLS", bytes))
        val stored = SourceWorkbookStore.fileFor(filesDir, "wb-2", "XLS")
        assertEquals("wb-2.xls", stored.name)
        stored.writeBytes("tampered-bytes".toByteArray())
        assertNull(SourceWorkbookStore.loadVerified(filesDir, "wb-2", "XLS", sha))
    }

    @Test fun clearingTheLoadedTableCanDeleteTheStoredCopy() {
        assertTrue(SourceWorkbookStore.save(filesDir, "wb-delete", "XLS", "bytes".toByteArray()))
        val stored = SourceWorkbookStore.fileFor(filesDir, "wb-delete", "XLS")
        assertTrue(stored.isFile)
        assertTrue(SourceWorkbookStore.delete(filesDir, "wb-delete", "XLS"))
        assertFalse(stored.exists())
        assertFalse(SourceWorkbookStore.delete(filesDir, "wb-delete", "XLS"))
    }
}
