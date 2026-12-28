package com.gradescan.local.excel

import com.gradescan.local.domain.model.ParsedWorkbook
import java.security.MessageDigest

object WorkbookReader {
    /** Detect by magic bytes, not just filename, so renamed downloads still work. */
    fun read(bytes: ByteArray, fileName: String = ""): ParsedWorkbook {
        if (bytes.isEmpty()) error("文件为空")
        val isZip = bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        val isOle = bytes.size >= 8 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()
        return when {
            isZip -> XlsxWorkbookReader.read(bytes)
            isOle -> XlsWorkbookReader.read(bytes)
            fileName.endsWith(".xlsx", true) -> XlsxWorkbookReader.read(bytes)
            else -> error("仅支持 Excel 97-2003 .xls 与 .xlsx 名单文件")
        }
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
