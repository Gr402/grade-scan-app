package com.gradescan.local.domain.update

/**
 * Pure semantic-version comparison used for GitHub Release tags.
 *
 * Supports `major.minor.patch`, optional leading `v`, optional dot-separated pre-release
 * identifiers and optional build metadata. Build metadata is ignored. Numeric pre-release
 * identifiers compare numerically (beta.10 > beta.2), and a pre-release is older than the
 * corresponding normal release (0.3.0-beta.1 < 0.3.0).
 */
object VersionMath {
    private val TAG_PATTERN = Regex(
        """^[vV]?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$"""
    )

    private data class Parsed(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: List<String>,
    )

    private fun parse(raw: String): Parsed? {
        val match = TAG_PATTERN.matchEntire(raw.trim()) ?: return null
        val pre = match.groupValues[4]
        val identifiers = if (pre.isEmpty()) emptyList() else pre.split('.')
        if (identifiers.any { it.isEmpty() }) return null
        return Parsed(
            major = match.groupValues[1].toIntOrNull() ?: return null,
            minor = match.groupValues[2].toIntOrNull() ?: return null,
            patch = match.groupValues[3].toIntOrNull() ?: return null,
            preRelease = identifiers,
        )
    }

    /**
     * Returns a negative value, zero or a positive value when [left] is older than, equal to or
     * newer than [right]. Returns null when either tag is not a recognised version.
     */
    fun compare(left: String, right: String): Int? {
        val a = parse(left) ?: return null
        val b = parse(right) ?: return null
        if (a.major != b.major) return a.major.compareTo(b.major)
        if (a.minor != b.minor) return a.minor.compareTo(b.minor)
        if (a.patch != b.patch) return a.patch.compareTo(b.patch)
        if (a.preRelease.isEmpty() && b.preRelease.isEmpty()) return 0
        if (a.preRelease.isEmpty()) return 1
        if (b.preRelease.isEmpty()) return -1
        val shared = minOf(a.preRelease.size, b.preRelease.size)
        for (i in 0 until shared) {
            val x = a.preRelease[i]
            val y = b.preRelease[i]
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            val result = when {
                xn != null && yn != null -> xn.compareTo(yn)
                xn != null && yn == null -> -1
                xn == null && yn != null -> 1
                else -> x.compareTo(y)
            }
            if (result != 0) return result
        }
        return a.preRelease.size.compareTo(b.preRelease.size)
    }

    /** True only when both versions parse and [candidate] is strictly newer. */
    fun isNewer(candidate: String, current: String): Boolean =
        (compare(candidate, current) ?: 0) > 0
}
