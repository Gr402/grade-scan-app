package com.gradescan.local

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gradescan.local.data.IncomingRosterStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Covers receiving xls/xlsx from WeChat / Share: manifest filters, content-URI copy and SEND
 * extraction. The debug-only FileProvider (src/debug) simulates WeChat's granted content URI.
 */
@RunWith(AndroidJUnit4::class)
class IncomingRosterInstrumentedTest {
    private lateinit var context: Context
    private val authority = "com.gradescan.local.debugfiles"
    private val xlsx = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    private val xls = "application/vnd.ms-excel"

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After fun tearDown() {
        File(context.cacheDir, IncomingRosterStore.DIR_NAME).listFiles()?.forEach { it.delete() }
        listOf("incoming test roster.xlsx", "incoming empty.xlsx").forEach {
            File(context.cacheDir, it).delete()
        }
    }

    @Test fun manifestAdvertisesXlsXlsxViewToFileOpenActivity() {
        val pm = context.packageManager
        for (mime in listOf(xls, xlsx)) {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(
                Uri.parse("content://com.tencent.mm.external.fileprovider/roster"), mime,
            )
            val handlers = pm.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            assertTrue(
                "VIEW $mime should resolve to FileOpenActivity",
                handlers.any {
                    it.activityInfo.packageName == context.packageName &&
                        it.activityInfo.name == FileOpenActivity::class.java.name
                },
            )
            val send = Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.tencent.mm.external.fileprovider/roster"))
            val sendHandlers = pm.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)
            assertTrue(
                "SEND $mime should resolve to FileOpenActivity",
                sendHandlers.any { it.activityInfo.name == FileOpenActivity::class.java.name },
            )
        }
    }

    @Test fun cacheCopiesContentUriIntoOwnedCacheWithNameAndBytes() {
        val source = File(context.cacheDir, "incoming test roster.xlsx")
        val bytes = "PK\u0003\u0004fake-roster-xlsx-bytes".toByteArray()
        source.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, authority, source)

        val incoming = IncomingRosterStore.cache(context, uri)
        assertEquals("incoming test roster.xlsx", incoming.displayName)
        assertEquals(bytes.size, incoming.bytes)
        assertArrayEquals(bytes, File(incoming.path).readBytes())
        assertTrue(File(incoming.path).name.startsWith("incoming_"))
        assertTrue(File(incoming.path).name.endsWith(".xlsx"))
        assertTrue(IncomingRosterStore.isOwnedCacheFile(context.cacheDir, incoming.path))
        // The source path itself is outside our private incoming cache and must never be accepted
        // from an intent extra passed to the exported MainActivity.
        assertFalse(IncomingRosterStore.isOwnedCacheFile(context.cacheDir, source.absolutePath))
        // A second incoming file must not invalidate the copy referenced by an earlier dialog.
        val second = File(context.cacheDir, "incoming test roster.xlsx")
        val other = File(context.cacheDir, "incoming empty.xlsx").apply { writeBytes(bytes) }
        try {
            val secondIncoming = IncomingRosterStore.cache(context, FileProvider.getUriForFile(context, authority, other))
            assertNotNull(secondIncoming)
            assertTrue(File(incoming.path).exists())
            assertTrue(File(secondIncoming.path).exists())
            assertTrue(IncomingRosterStore.isOwnedCacheFile(context.cacheDir, incoming.path))
            assertTrue(IncomingRosterStore.isOwnedCacheFile(context.cacheDir, secondIncoming.path))
        } finally {
            File(other.absolutePath).delete()
            File(second.absolutePath).delete()
        }
    }

    @Test fun emptyOrUnreadableContentUriFailsCleanly() {
        val empty = File(context.cacheDir, "incoming empty.xlsx").apply { writeBytes(ByteArray(0)) }
        val uri = FileProvider.getUriForFile(context, authority, empty)
        val result = runCatching { IncomingRosterStore.cache(context, uri) }
        assertTrue(result.isFailure)
        val leftovers = File(context.cacheDir, IncomingRosterStore.DIR_NAME).listFiles().orEmpty().toList()
        assertTrue("failed copy must not leave a pending incoming file", leftovers.isEmpty())
    }

    @Test fun extractUriHandlesViewSendSendMultipleAndClipData() {
        val uri = Uri.parse("content://com.tencent.mm.external.fileprovider/roster.xlsx")
        assertEquals(uri, IncomingRosterStore.extractUri(Intent(Intent.ACTION_VIEW, uri)))
        val send = Intent(Intent.ACTION_SEND).setType(xlsx).putExtra(Intent.EXTRA_STREAM, uri)
        assertEquals(uri, IncomingRosterStore.extractUri(send))
        val multi = Intent(Intent.ACTION_SEND_MULTIPLE).setType(xlsx)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri))
        assertEquals(uri, IncomingRosterStore.extractUri(multi))
        // Some launchers deliver only ClipData; the first item is the roster.
        val clip = Intent(Intent.ACTION_VIEW).apply {
            clipData = android.content.ClipData.newRawUri("roster", uri)
        }
        assertEquals(uri, IncomingRosterStore.extractUri(clip))
        assertEquals(null, IncomingRosterStore.extractUri(Intent(Intent.ACTION_MAIN)))
    }

}
