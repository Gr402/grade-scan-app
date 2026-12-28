package com.gradescan.local.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID

/** A verified app-private cache copy of a roster received from another app (e.g. WeChat). */
data class IncomingRoster(val path: String, val displayName: String, val bytes: Int)

/**
 * Handles Excel files delivered to the app through ACTION_VIEW / ACTION_SEND (WeChat
 * "用其他应用打开 / 更多打开方式", file managers, other apps).
 *
 * The caller's content-URI grant only lasts while its launch is active, so the file is copied into
 * app-private cache before routing to PermissionActivity/MainActivity. The user still confirms the
 * import; no roster is replaced silently and no storage permission is required.
 */
object IncomingRosterStore {
    const val DIR_NAME = "incoming_roster"
    const val MAX_BYTES = 30 * 1024 * 1024
    const val EXTRA_PATH = "com.gradescan.local.extra.INCOMING_ROSTER_PATH"
    const val EXTRA_NAME = "com.gradescan.local.extra.INCOMING_ROSTER_NAME"

    /** Pure: internal copy extension; WorkbookReader still detects the real format by magic bytes. */
    fun copyExtension(displayName: String, mimeType: String?): String {
        val lower = displayName.lowercase()
        if (lower.endsWith(".xls")) return "xls"
        if (lower.endsWith(".xlsx")) return "xlsx"
        val type = mimeType.orEmpty().lowercase()
        return when {
            type.contains("spreadsheetml") -> "xlsx"
            type.contains("excel") -> "xls"
            else -> "xlsx"
        }
    }

    /**
     * Pure: exported entry points must never read an arbitrary path from an intent extra.
     * Only a regular "incoming_*" file directly inside cacheDir/incoming_roster is accepted.
     */
    fun isOwnedCacheFile(cacheDir: File, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching {
            val base = File(cacheDir, DIR_NAME).canonicalFile
            val file = File(path).canonicalFile
            file.parentFile == base && file.isFile && file.name.startsWith("incoming_")
        }.getOrDefault(false)
    }

    /** Gets the file URI from VIEW (data/ClipData) or SEND/SEND_MULTIPLE (EXTRA_STREAM/ClipData). */
    fun extractUri(intent: Intent?): Uri? {
        if (intent == null) return null
        when (intent.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let { return it }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.firstOrNull()?.let { return it }
            }
        }
        intent.data?.let { return it }
        val clip = intent.clipData
        if (clip != null && clip.itemCount > 0) clip.getItemAt(0).uri?.let { return it }
        return null
    }

    /** Forwards only our two pending-import extras (PermissionActivity → MainActivity). */
    fun forwardPending(source: Intent, target: Intent) {
        source.getStringExtra(EXTRA_PATH)?.let { target.putExtra(EXTRA_PATH, it) }
        source.getStringExtra(EXTRA_NAME)?.let { target.putExtra(EXTRA_NAME, it) }
    }

    /** Copies the delivered URI into app-private cache while the caller's URI grant is valid. */
    fun cache(context: Context, uri: Uri): IncomingRoster {
        val resolver = context.contentResolver
        val name = displayName(context, uri)
        val dir = File(context.cacheDir, DIR_NAME).apply { mkdirs() }
        // A pending confirmation dialog may still reference a copy; keep recent files so two
        // incoming intents cannot invalidate each other. Prune only week-old abandoned copies.
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("incoming_") && f.lastModified() < cutoff) {
                runCatching { f.delete() }
            }
        }
        val target = File(dir, "incoming_${UUID.randomUUID()}.${copyExtension(name, runCatching { resolver.getType(uri) }.getOrNull())}")
        var total = 0
        try {
            val input = resolver.openInputStream(uri) ?: error("无法打开该 Excel 文件")
            input.use { ins ->
                target.outputStream().use { out ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) error("文件超过 ${MAX_BYTES / 1024 / 1024} MB 限制，无法导入")
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total == 0) error("文件为空，无法导入")
            return IncomingRoster(target.absolutePath, name, total)
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    private fun displayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        val fallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        return queried?.takeIf { it.isNotBlank() } ?: fallback ?: "名单文件"
    }
}
