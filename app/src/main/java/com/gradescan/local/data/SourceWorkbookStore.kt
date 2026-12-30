package com.gradescan.local.data

import java.io.File
import java.security.MessageDigest

/**
 * App-private copy of the original workbook bytes read during roster indexing.
 *
 * Export packages include this copy so a generic AI Harness can inspect/compare the exact source
 * workbook (headers, row/cell addresses) without having the phone or any App-specific plugin.
 * Stored under filesDir/source_workbooks/<workbook_id>.<xls|xlsx>. Not part of the grade DB.
 */
object SourceWorkbookStore {
    const val DIR_NAME = "source_workbooks"

    fun extensionFor(format: String): String =
        if (format.equals("XLS", ignoreCase = true) || format.equals("xls", ignoreCase = true)) "xls" else "xlsx"

    fun exportEntryName(format: String): String = "source_workbook.${extensionFor(format)}"

    fun dir(filesDir: File): File = File(filesDir, DIR_NAME)

    fun fileFor(filesDir: File, workbookId: String, format: String): File =
        File(dir(filesDir), "$workbookId.${extensionFor(format)}")

    /** Saves atomically (temp file + rename). Returns true when the copy is on disk. */
    fun save(filesDir: File, workbookId: String, format: String, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return runCatching {
            val d = dir(filesDir).apply { mkdirs() }
            val target = File(d, "$workbookId.${extensionFor(format)}")
            val tmp = File(d, "$workbookId.${extensionFor(format)}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    /** Returns the stored copy only when it exists and its SHA-256 still matches the indexed workbook. */
    fun loadVerified(
        filesDir: File?, workbookId: String, format: String, expectedSha256: String,
    ): ByteArray? {
        if (filesDir == null) return null
        return runCatching {
            val f = fileFor(filesDir, workbookId, format)
            if (!f.isFile) return@runCatching null
            val bytes = f.readBytes()
            if (sha256Hex(bytes) == expectedSha256) bytes else null
        }.getOrNull()
    }

    /**
     * Deletes the app-private source copy for [workbookId]. Only called after the DB no longer
     * references the workbook, so a shared copy is never removed while another task needs it.
     */
    fun delete(filesDir: File, workbookId: String, format: String): Boolean =
        runCatching { fileFor(filesDir, workbookId, format).delete() }.getOrDefault(false)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
