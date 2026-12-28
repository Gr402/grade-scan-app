package com.gradescan.local.domain.ocr

import com.gradescan.local.domain.identity.Normalizer
import com.gradescan.local.domain.identity.RosterIndex
import com.gradescan.local.domain.model.ParsedFields
import com.gradescan.local.domain.model.RosterStudent

/**
 * Recovers identity evidence from real-world headers that do not print every 「姓名：」「班级：」 label.
 * Example observed in the field: 「江苏安全职业技术学院 新汽5班 朱瑞宸」.
 *
 * Safety boundaries:
 * - labelled fields from [IdentityFieldParser] always win;
 * - name fallback ONLY accepts an EXACT normalized roster name as a standalone token, or as the
 *   unambiguous prefix/suffix of a longer OCR token (no spaces from ML Kit). No fuzzy/pinyin guess;
 * - class fallback resolves a unique conservative abbreviation (same class number + abbreviated
 *   characters appearing in order in the full major name), e.g. 新汽5班 -> 26新能源汽车检测与维修技术5班;
 *   if more than one roster class could match, it stays unresolved (unknown).
 */
object RosterAwareEvidenceExtractor {
    private val tokenSplit = Regex("""[\s,，;；:：|/\\]+""")
    private val classNumber = Regex("""(\d+)班""")

    fun enrich(base: ParsedFields, rawText: String, roster: RosterIndex): ParsedFields {
        var name = base.name
        var className = base.className
        if (name == null) name = extractUnlabelledName(rawText, roster)
        val currentClassNorm = className?.let(Normalizer::normalizeClassName)?.takeIf { it.isNotEmpty() }
        if (currentClassNorm == null || currentClassNorm !in roster.classMembers) {
            val resolved = extractClassAlias(rawText, roster)
                ?: className?.let { extractClassAlias(it, roster) }
            if (resolved != null) className = resolved
        }
        return base.copy(name = name, className = className)
    }

    internal fun extractUnlabelledName(rawText: String, roster: RosterIndex): String? {
        val tokens = rawText.replace('\n', ' ').split(tokenSplit)
            .map { Normalizer.normalizeName(it) }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        // 1) Exact whole-token roster names (normal printed/spacing layout).
        val exactNames = LinkedHashSet<String>()
        for (token in tokens) {
            val hits = roster.byName[token] ?: continue
            hits.firstOrNull()?.normalizedName?.let { exactNames.add(it) }
        }
        if (exactNames.size == 1) {
            return roster.byName[exactNames.first()]?.firstOrNull()?.name
        }
        if (exactNames.size > 1) return null // several different full names are ambiguous

        // 2) ML Kit may omit spaces between printed columns. Accept an unambiguous name at the
        //    start/end of a longer token (longest matching roster name wins inside each token).
        val embedded = LinkedHashSet<String>()
        var ambiguous = false
        for (token in tokens) {
            if (token.length < 3) continue
            val hits = roster.students.filter { s ->
                val n = s.normalizedName
                n.length >= 2 && n != token && token.length >= n.length + 2 &&
                    (token.endsWith(n) || token.startsWith(n))
            }
            if (hits.isEmpty()) continue
            val longest = hits.maxOf { it.normalizedName.length }
            val longestNames = hits.filter { it.normalizedName.length == longest }.map { it.normalizedName }.distinct()
            if (longestNames.size == 1) embedded.add(longestNames.first())
            else ambiguous = true
        }
        if (ambiguous || embedded.size != 1) return null
        return roster.byName[embedded.first()]?.firstOrNull()?.name
    }

    internal fun extractClassAlias(text: String, roster: RosterIndex): String? {
        if (text.isBlank()) return null
        val compact = Normalizer.nfkc(text).replace(Regex("""\s+"""), "")
        val numberMatches = classNumber.findAll(compact).toList()
        if (numberMatches.isEmpty()) return null
        val classes = roster.students.distinctBy { it.classId }.mapNotNull { s -> classInfo(s) }
        if (classes.isEmpty()) return null

        for (m in numberMatches) {
            val number = m.groupValues[1].trimStart('0').ifEmpty { "0" }
            val start = m.range.first
            val maxLen = minOf(8, start)
            for (len in maxLen downTo 2) {
                val window = compact.substring(start - len, start)
                val abbr = window.dropWhile { it in '0'..'9' }.filter { it.isLetter() }
                if (abbr.length < 2) continue
                val matched = classes.filter { info ->
                    info.number == number && isSubsequence(abbr, info.major)
                }
                if (matched.size == 1) return matched.first().rawName
                if (matched.size > 1) return null // ambiguous abbreviation, never guess a class
            }
        }
        return null
    }

    private data class ClassInfo(val rawName: String, val number: String, val major: String)

    private fun classInfo(s: RosterStudent): ClassInfo? {
        val norm = Normalizer.normalizeClassName(s.className)
        val m = classNumber.find(norm) ?: return null
        return ClassInfo(
            rawName = s.className,
            number = m.groupValues[1].trimStart('0').ifEmpty { "0" },
            major = norm.substring(0, m.range.first),
        )
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        var i = 0
        for (c in haystack) {
            if (i < needle.length && c == needle[i]) i++
            if (i == needle.length) return true
        }
        return needle.isEmpty()
    }
}
