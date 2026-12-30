package com.gradescan.local

import com.gradescan.local.data.ExportShareStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ExportShareStoreTest {
    private lateinit var cacheDir: File

    @Before fun setUp() {
        cacheDir = Files.createTempDirectory("gradescan-share-store").toFile()
    }

    @After fun tearDown() {
        cacheDir.deleteRecursively()
    }

    @Test fun sanitizeKeepsOnlyAZipBasename() {
        assertEquals("gradescan-abc-20260101-120000.zip", ExportShareStore.sanitizeFileName("gradescan-abc-20260101-120000.zip"))
        assertEquals("成绩导出.zip", ExportShareStore.sanitizeFileName("子目录/成绩导出.zip"))
        assertEquals("report.zip", ExportShareStore.sanitizeFileName("report"))
        assertEquals("gradescan-export.zip", ExportShareStore.sanitizeFileName("   "))
        val hostile = ExportShareStore.sanitizeFileName("..\\..\\evil\u0000name.zip")
        assertFalse(hostile.contains('/'))
        assertFalse(hostile.contains('\\'))
        assertFalse(hostile.contains('\u0000'))
        assertFalse(hostile.contains(".."))
        assertTrue(hostile.endsWith(".zip"))
    }

    @Test fun prepareWritesIntoTheProvidersShareDirectory() {
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        val file = ExportShareStore.prepare(cacheDir, "../../export\u0000.zip", bytes)
        val shareRoot = File(cacheDir, ExportShareStore.DIR_NAME).canonicalFile
        assertTrue(file.canonicalPath.startsWith(shareRoot.path + File.separator))
        assertTrue(file.isFile)
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(file.name.endsWith(".zip"))
    }

    @Test fun prepareUsesAFreshDirectoryEachTime() {
        val first = ExportShareStore.prepare(cacheDir, "same.zip", byteArrayOf(1))
        val second = ExportShareStore.prepare(cacheDir, "same.zip", byteArrayOf(2))
        assertNotEquals(first.parentFile, second.parentFile)
        assertArrayEquals(byteArrayOf(1), first.readBytes())
        assertArrayEquals(byteArrayOf(2), second.readBytes())
    }

    @Test fun retainsAtMostThreeExportDirectoriesAndClearsEverything() {
        val dirs = ArrayList<File>()
        for (i in 1..5) {
            val file = ExportShareStore.prepare(cacheDir, "same.zip", byteArrayOf(i.toByte()))
            dirs.add(file.parentFile!!)
            dirs.forEachIndexed { index, dir -> dir.setLastModified(1_000L + index) }
        }
        val root = File(cacheDir, ExportShareStore.DIR_NAME)
        val remaining = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        assertEquals(3, remaining.size)
        assertTrue(remaining.any { it.canonicalFile == dirs.last().canonicalFile })
        ExportShareStore.clear(cacheDir)
        assertFalse(root.exists())
    }

    @Test fun emptyZipIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ExportShareStore.prepare(cacheDir, "empty.zip", ByteArray(0))
        }
    }
}
