package com.gradescan.local.domain.identity

import java.text.Normalizer as JavaNormalizer
import java.util.UUID

/** Pure normalization helpers shared by import and OCR identity. Raw values are kept elsewhere. */
object Normalizer {
    private val whitespace = Regex("\\s+")

    fun nfkc(raw: String): String = JavaNormalizer.normalize(raw, JavaNormalizer.Form.NFKC).trim()

    /**
     * Keep letters/digits only (Unicode aware). This removes separators, full-width
     * punctuation and stray spaces so OCR variants of the same name compare consistently.
     * The raw OCR text is always stored separately.
     */
    fun normalizeName(raw: String): String {
        val n = nfkc(raw)
        return buildString {
            for (c in n) if (Character.isLetterOrDigit(c)) append(c)
        }
    }

    /**
     * Student numbers are strings and leading zeros are significant.
     * Accept numeric-excel artifacts like "20260101.0" from our own readers; reject
     * ambiguous non-digit values rather than inventing digits.
     */
    fun normalizeStudentNumber(raw: String): String? {
        var v = nfkc(raw).replace(whitespace, "")
        if (v.isEmpty()) return null
        if (Regex("^\\d+\\.0+$").matches(v)) v = v.substringBefore('.')
        if (!v.all { it in '0'..'9' }) return null
        return v
    }

    /** NFKC + whitespace removal + lowercase; preserves brackets, '+' and other class-name characters. */
    fun normalizeClassName(raw: String): String =
        nfkc(raw).replace(whitespace, "").lowercase()

    fun normalizeHeader(raw: String): String =
        nfkc(raw).replace(whitespace, "").replace(":", "").replace("：", "").lowercase()

    /** Internal stable IDs are independent from real student numbers. */
    fun stableId(scope: String, key: String): String =
        UUID.nameUUIDFromBytes("gradescan:v1:$scope:$key".toByteArray(Charsets.UTF_8)).toString()

    /** A short safe fingerprint for local filenames; not a secret. */
    fun shortId(id: String): String = id.replace("-", "").take(12)
}

fun String?.normalizedOrNull(): String? = this?.let(Normalizer::normalizeName)?.takeIf { it.isNotEmpty() }
