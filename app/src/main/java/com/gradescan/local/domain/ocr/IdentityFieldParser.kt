package com.gradescan.local.domain.ocr

import com.gradescan.local.domain.model.ParsedFields

/**
 * Extracts only directly printed values associated with 姓名/班级/学号 labels from local OCR text.
 * It never does fuzzy dictionary correction or digit substitution: ambiguous values stay absent.
 * Raw OCR text is stored separately and never overwritten by these parsed fields.
 */
object IdentityFieldParser {
    private val labelRegex = Regex("""(姓\s*名|班\s*级|学\s*号|成\s*绩)\s*[:：]?""")
    private val nameSeparators = setOf('·', '•', '・', '‧', '.', '-', '－', '–', '—')
    private val edgeJunk = charArrayOf(' ', '\t', '：', ':', '，', ',', ';', '；', '。', '.', '．', '|', '/', '\\')
    private val classAllowedExtra = setOf('(', ')', '（', '）', '+', '＋', '-', '－', '_', '.', '·', '&', '＆')

    fun parse(rawText: String): ParsedFields {
        var name: String? = null
        var className: String? = null
        var number: String? = null
        val text = rawText.replace('\u3000', ' ').replace("\r", "")
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

        // 1) Inline labels: 「姓名：张三 班级：测试一班 学号：20260101」.
        for (line in lines) {
            val matches = labelRegex.findAll(line).toList()
            for ((index, m) in matches.withIndex()) {
                val label = m.groupValues[1].filterNot { it.isWhitespace() }
                val start = m.range.last + 1
                val end = if (index + 1 < matches.size) matches[index + 1].range.first else line.length
                val value = line.substring(start, end).trim(*edgeJunk).trim()
                assign(label, value, name, className, number)?.let { updated ->
                    name = updated.first
                    className = updated.second
                    number = updated.third
                }
            }
        }

        // 2) Two-line grid: label row followed by a token row (common printed header tables).
        if (name == null) {
            for (i in lines.indices) {
                val line = lines[i]
                val labels = labelRegex.findAll(line).map { it.groupValues[1].filterNot(Char::isWhitespace) }.toList()
                if (labels.size < 2) continue
                val leftover = labelRegex.replace(line, "").replace(Regex("""[\s:：|/\\]+"""), "")
                if (leftover.isNotEmpty()) continue
                val tokenLine = lines.getOrNull(i + 1) ?: continue
                if (labelRegex.containsMatchIn(tokenLine)) continue
                val tokens = tokenLine.split(Regex("""\s+""")).filter { it.isNotBlank() }
                if (tokens.size < labels.size) continue
                for ((j, label) in labels.withIndex()) {
                    assign(label, tokens[j].trim(*edgeJunk), name, className, number)?.let { updated ->
                        name = updated.first
                        className = updated.second
                        number = updated.third
                    }
                }
                if (name != null) break
            }
        }

        // 3) Label on one line, value on the next line.
        if (name == null) {
            for (i in lines.indices) {
                val label = labelRegex.matchEntire(lines[i]) ?: continue
                val l = label.groupValues[1].filterNot(Char::isWhitespace)
                val next = lines.getOrNull(i + 1) ?: continue
                if (labelRegex.containsMatchIn(next)) continue
                assign(l, next.trim(*edgeJunk).trim(), name, className, number)?.let { updated ->
                    name = updated.first
                    className = updated.second
                    number = updated.third
                }
            }
        }
        return ParsedFields(name = name, className = className, studentNumber = number)
    }

    private fun assign(
        label: String, rawValue: String,
        name: String?, className: String?, number: String?,
    ): Triple<String?, String?, String?>? {
        if (rawValue.isBlank()) return null
        return when (label) {
            "姓名" -> if (name == null) Triple(validName(rawValue), className, number) else null
            "班级" -> if (className == null) Triple(name, validClass(rawValue), number) else null
            "学号" -> if (number == null) Triple(name, className, validNumber(rawValue)) else null
            else -> null // 成绩 is deliberately not interpreted here
        }
    }

    private fun validName(raw: String): String? {
        val compact = raw.filterNot(Char::isWhitespace).trim(*edgeJunk).trim()
        if (compact.length !in 2..20) return null
        var i = 0
        while (i < compact.length) {
            val cp = compact.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val ok = Character.isLetter(cp) || (ch.length == 1 && ch[0] in nameSeparators)
            if (!ok) return null
            i += Character.charCount(cp)
        }
        // Canonicalize name-part separators only; raw OCR remains in the scan result.
        return buildString {
            for (ch in compact) append(if (ch in nameSeparators) '·' else ch)
        }
    }

    private fun validClass(raw: String): String? {
        val compact = raw.filterNot(Char::isWhitespace).trim(*edgeJunk).trim()
        if (compact.isEmpty() || compact.length > 40) return null
        if (compact.none { Character.isLetterOrDigit(it) || it in '\u4e00'..'\u9fff' }) return null
        return if (compact.all { Character.isLetterOrDigit(it) || it in classAllowedExtra }) compact else null
    }

    private fun validNumber(raw: String): String? {
        val compact = raw.filterNot(Char::isWhitespace).trim(*edgeJunk).trim()
        if (compact.length !in 4..24) return null
        val sb = StringBuilder()
        for (ch in compact) {
            val ascii = when (ch) {
                in '\uFF10'..'\uFF19' -> ('0'.code + (ch.code - 0xFF10)).toChar()
                else -> ch
            }
            if (ascii !in '0'..'9') return null
            sb.append(ascii)
        }
        return sb.toString() // leading zeros preserved
    }
}
