package com.gradescan.local.excel

import com.gradescan.local.domain.model.ParsedWorkbook
import com.gradescan.local.domain.model.SheetData
import jxl.Cell
import jxl.CellType
import jxl.NumberCell
import jxl.Workbook
import jxl.WorkbookSettings
import java.io.ByteArrayInputStream
import java.math.BigDecimal

/** Reads legacy BIFF .xls files fully on-device via the pure-Java JXL library. */
object XlsWorkbookReader {
    fun read(bytes: ByteArray): ParsedWorkbook {
        val settings = WorkbookSettings().apply {
            setSuppressWarnings(true)
            encoding = "UTF-8"
        }
        val wb = Workbook.getWorkbook(ByteArrayInputStream(bytes), settings)
        try {
            val sheets = ArrayList<SheetData>()
            for (s in 0 until wb.numberOfSheets) {
                val sheet = wb.getSheet(s)
                val rows = ArrayList<List<String>>(sheet.rows)
                for (r in 0 until sheet.rows) {
                    val row = ArrayList<String>(sheet.columns)
                    for (c in 0 until sheet.columns) {
                        row.add(cellText(sheet.getCell(c, r)))
                    }
                    rows.add(row)
                }
                sheets.add(SheetData(sheet.name, rows))
            }
            return ParsedWorkbook("XLS", sheets)
        } finally {
            wb.close()
        }
    }

    private fun cellText(cell: Cell?): String {
        if (cell == null) return ""
        return when (cell.type) {
            CellType.EMPTY, CellType.ERROR, CellType.FORMULA_ERROR -> ""
            CellType.NUMBER, CellType.NUMBER_FORMULA -> {
                val displayed = runCatching { cell.contents }.getOrNull()?.trim().orEmpty()
                // Respect display formats such as leading zeros where JXL exposes them as plain digits.
                if (displayed.isNotEmpty() && displayed.all { it in '0'..'9' }) return displayed
                val value = (cell as? NumberCell)?.value ?: return displayed
                numberToPlain(value)
            }
            CellType.BOOLEAN, CellType.BOOLEAN_FORMULA -> {
                runCatching { cell.contents }.getOrNull()?.trim().orEmpty()
            }
            else -> runCatching { cell.contents }.getOrNull()?.trim().orEmpty()
        }
    }

    internal fun numberToPlain(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        if (value == Math.rint(value) && kotlin.math.abs(value) < 9.0e15) {
            return BigDecimal.valueOf(value).setScale(0).toPlainString()
        }
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    }
}
