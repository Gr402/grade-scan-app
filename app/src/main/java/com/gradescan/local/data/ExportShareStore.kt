package com.gradescan.local.data

import java.io.File
import java.util.UUID

/**
 * App-private cache of exported ZIP files prepared for WeChat sharing through FileProvider.
 * Only files inside `cacheDir/share/` are ever exposed by the provider. A new export gets its
 * own directory so an in-flight share URI cannot be overwritten by a later export; only the
 * three most recent export directories are retained.
 */
object ExportShareStore {
    const val DIR_NAME = "share"
    private const val KEEP_EXPORT_DIRS = 3

    fun dir(cacheDir: File): File = File(cacheDir, DIR_NAME)

    fun sanitizeFileName(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = buildString {
            for (ch in base) {
                append(if (ch.code < 32 || ch in "\\/:*?\"<>|") '_' else ch)
            }
        }.trim('.', ' ').ifBlank { "gradescan-export" }
        val safe = if (cleaned.endsWith(".zip", ignoreCase = true)) cleaned else "$cleaned.zip"
        return safe.take(160)
    }

    /** Writes [bytes] to a fresh export directory and returns the shareable ZIP file. */
    fun prepare(cacheDir: File, fileName: String, bytes: ByteArray): File {
        require(bytes.isNotEmpty()) { "导出 ZIP 为空，无法分享" }
        val root = dir(cacheDir).apply { mkdirs() }
        val oldDirs = root.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        for (old in oldDirs.drop(KEEP_EXPORT_DIRS - 1)) {
            runCatching { old.deleteRecursively() }
        }
        val token = System.currentTimeMillis().toString(36) + "-" + UUID.randomUUID().toString().take(8)
        val exportDir = File(root, "export-$token").apply { mkdirs() }
        val target = File(exportDir, sanitizeFileName(fileName))
        val tmp = File(exportDir, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        return target
    }

    /** Removes all cached share ZIPs, e.g. after clearing entered data or the loaded table. */
    fun clear(cacheDir: File) {
        runCatching { dir(cacheDir).deleteRecursively() }
    }
}
