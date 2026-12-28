package com.gradescan.local.excel

import com.gradescan.local.domain.model.ParsedWorkbook
import com.gradescan.local.domain.model.SheetData
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Small local XLSX reader built on the JDK/Android ZIP + DOM APIs.
 * Covers normal roster workbooks: shared strings, inline strings, numeric/text/boolean cells.
 * It deliberately reads only roster data and never evaluates formulas.
 */
object XlsxWorkbookReader {
    private const val MAX_ENTRY_BYTES = 64 * 1024 * 1024

    fun read(bytes: ByteArray): ParsedWorkbook {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.trimStart('/')
                if (!entry.isDirectory && isNeeded(name)) {
                    entries[name] = readLimited(zip)
                }
                zip.closeEntry()
            }
        }
        val workbook = entries["xl/workbook.xml"]?.let(::parseXml)
            ?: error("不是有效的 XLSX：缺少 xl/workbook.xml")
        val rels = entries["xl/_rels/workbook.xml.rels"]?.let(::parseXml)
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::parseXml)
        val shared = ArrayList<String>()
        sharedStrings?.let { doc ->
            val si = doc.getElementsByTagNameNS("*", "si")
            for (i in 0 until si.length) {
                val el = si.item(i) as Element
                val ts = el.getElementsByTagNameNS("*", "t")
                val sb = StringBuilder()
                for (j in 0 until ts.length) sb.append(ts.item(j).textContent ?: "")
                shared.add(sb.toString())
            }
        }
        val targets = HashMap<String, String>()
        rels?.let { doc ->
            val list = doc.getElementsByTagNameNS("*", "Relationship")
            for (i in 0 until list.length) {
                val el = list.item(i) as Element
                val id = el.getAttribute("Id")
                val target = el.getAttribute("Target")
                if (id.isNotEmpty() && target.isNotEmpty()) targets[id] = target
            }
        }
        val sheets = ArrayList<SheetData>()
        val sheetEls = workbook.getElementsByTagNameNS("*", "sheet")
        for (i in 0 until sheetEls.length) {
            val el = sheetEls.item(i) as Element
            val name = el.getAttribute("name")
            var relId = el.getAttribute("r:id")
            if (relId.isEmpty()) {
                val attrs = el.attributes
                for (j in 0 until attrs.length) {
                    val attr = attrs.item(j)
                    if (attr.nodeName.endsWith(":id")) relId = attr.nodeValue
                }
            }
            val target = targets[relId] ?: continue
            val path = normalizeTarget(target)
            val sheetBytes = entries[path] ?: continue
            sheets.add(SheetData(name, parseSheet(parseXml(sheetBytes), shared)))
        }
        if (sheets.isEmpty()) error("XLSX 中没有可读取的工作表")
        return ParsedWorkbook("XLSX", sheets)
    }

    private fun isNeeded(name: String): Boolean =
        name == "xl/workbook.xml" || name == "xl/_rels/workbook.xml.rels" ||
            name == "xl/sharedStrings.xml" || name.startsWith("xl/worksheets/") && name.endsWith(".xml")

    private fun normalizeTarget(target: String): String {
        val t = target.replace('\\', '/').removePrefix("/")
        return if (t.startsWith("xl/")) t else "xl/$t"
    }

    private fun readLimited(input: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_ENTRY_BYTES) error("XLSX 内部文件过大，已拒绝解析")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun parseXml(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun parseSheet(doc: Document, shared: List<String>): List<List<String>> {
        val rowsOut = ArrayList<List<String>>()
        val rowEls = doc.getElementsByTagNameNS("*", "row")
        for (i in 0 until rowEls.length) {
            val rowEl = rowEls.item(i) as Element
            val rowIndex = rowEl.getAttribute("r").toIntOrNull()?.minus(1) ?: rowsOut.size
            while (rowsOut.size <= rowIndex) rowsOut.add(emptyList())
            val cellsByCol = sortedMapOf<Int, String>()
            val childEls = rowEl.childNodes
            for (n in 0 until childEls.length) {
                val c = childEls.item(n) as? Element ?: continue
                if (c.localName != "c") continue
                val ref = c.getAttribute("r")
                val col = columnIndex(ref)
                val t = c.getAttribute("t")
                val text = when (t) {
                    "s" -> {
                        val idx = firstChildText(c, "v").trim().toIntOrNull()
                        idx?.let { shared.getOrNull(it) }.orEmpty()
                    }
                    "inlineStr" -> {
                        val ts = c.getElementsByTagNameNS("*", "t")
                        buildString { for (j in 0 until ts.length) append(ts.item(j).textContent ?: "") }
                    }
                    "str" -> firstChildText(c, "v")
                    "b" -> firstChildText(c, "v").let { if (it == "1") "TRUE" else if (it == "0") "FALSE" else it }
                    "e" -> ""
                    else -> {
                        val v = firstChildText(c, "v")
                        if (v.isEmpty()) "" else numericCellText(v)
                    }
                }
                if (text.isNotEmpty()) cellsByCol[col] = text
            }
            val width = (cellsByCol.keys.maxOrNull() ?: -1) + 1
            val row = MutableList(width) { "" }
            for ((c, v) in cellsByCol) if (c < row.size) row[c] = v
            rowsOut[rowIndex] = row
        }
        return rowsOut
    }

    private fun firstChildText(parent: Element, local: String): String {
        val nodes = parent.getElementsByTagNameNS("*", local)
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.parentNode === parent) return n.textContent ?: ""
        }
        return ""
    }

    private fun columnIndex(cellRef: String): Int {
        var n = 0
        for (c in cellRef) {
            if (c in 'A'..'Z') n = n * 26 + (c - 'A' + 1)
            else if (c in 'a'..'z') n = n * 26 + (c - 'a' + 1)
            else break
        }
        return (n - 1).coerceAtLeast(0)
    }

    private fun numericCellText(v: String): String {
        val trimmed = v.trim()
        return runCatching {
            val bd = BigDecimal(trimmed)
            val stripped = bd.stripTrailingZeros()
            if (stripped.scale() <= 0) stripped.toBigIntegerExact().toString()
            else stripped.toPlainString()
        }.getOrDefault(trimmed)
    }
}
