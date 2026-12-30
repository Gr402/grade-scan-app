package com.gradescan.local

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.ExportShareStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ExportShareFileProviderInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After fun tearDown() {
        ExportShareStore.clear(context.cacheDir)
        File(context.cacheDir, "outside-share.txt").delete()
    }

    @Test fun preparedExportIsReadableThroughTheProviderButOtherCacheFilesAreNotExposed() {
        val bytes = "PK\u0003\u0004synthetic-export-for-share-test".toByteArray()
        val file = ExportShareStore.prepare(context.cacheDir, "synthetic-export.zip", bytes)
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        assertEquals("content", uri.scheme)
        assertTrue(uri.path.orEmpty().startsWith("/share/"))
        val readBack = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        assertArrayEquals(bytes, readBack)

        val outside = File(context.cacheDir, "outside-share.txt").apply { writeText("not shareable") }
        try {
            FileProvider.getUriForFile(context, authority, outside)
            fail("FileProvider must not expose cache files outside cacheDir/share/")
        } catch (_: IllegalArgumentException) {
            // expected: no configured root matches this path
        }
        assertFalse(File(context.cacheDir, ExportShareStore.DIR_NAME).listFiles().isNullOrEmpty())
    }
}
