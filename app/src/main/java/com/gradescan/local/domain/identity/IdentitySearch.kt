package com.gradescan.local.domain.identity

/**
 * Pure roster-keyword matching for the left-drawer identity search (manual selection).
 *
 * Matches a trimmed query against the student's name, student number and class name, so a
 * teacher can search by any of those fields. Uses the same normalization as OCR identity
 * comparison (NFKC, whitespace/punctuation tolerant) without losing leading zeros in numbers.
 * Kept free of Android types so it is covered by plain JVM tests.
 */
object IdentitySearch {
    fun matches(query: String, name: String, className: String, studentNumber: String?): Boolean {
        val raw = query.trim()
        if (raw.isEmpty()) return true
        val q = Normalizer.normalizeName(raw)
        val numberNorm = studentNumber?.let(Normalizer::normalizeStudentNumber)
        val nameMatch = q.isNotEmpty() && Normalizer.normalizeName(name).contains(q)
        val numberMatch = numberNorm != null &&
            (q.isNotEmpty() && numberNorm.contains(q) || studentNumber?.contains(raw) == true)
        val classNorm = Normalizer.normalizeClassName(className)
        val classQuery = Normalizer.normalizeClassName(raw)
        val classMatch = classNorm.contains(classQuery) || (q.isNotEmpty() && classNorm.contains(q.lowercase()))
        return nameMatch || numberMatch || classMatch
    }
}
