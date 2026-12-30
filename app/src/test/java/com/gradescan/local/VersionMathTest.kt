package com.gradescan.local

import com.gradescan.local.domain.update.VersionMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionMathTest {
    @Test fun coreVersionsCompareNumerically() {
        assertTrue(VersionMath.isNewer("0.10.0", "0.9.9"))
        assertTrue(VersionMath.isNewer("1.0.0", "0.99.99"))
        assertTrue(VersionMath.isNewer("0.3.1", "0.3.0"))
        assertFalse(VersionMath.isNewer("0.3.0", "0.3.0"))
        assertFalse(VersionMath.isNewer("0.2.9", "0.3.0"))
        assertEquals(0, VersionMath.compare("v0.3.0", "0.3.0+build.7"))
    }

    @Test fun prereleasesAreOlderThanTheMatchingRelease() {
        assertTrue(VersionMath.isNewer("0.3.0", "0.3.0-beta.1"))
        assertTrue(VersionMath.isNewer("0.3.0-beta.10", "0.3.0-beta.2"))
        assertTrue(VersionMath.isNewer("0.3.0-beta.2", "0.3.0-beta.1"))
        assertTrue(VersionMath.isNewer("0.2.0", "0.2.0-beta.1"))
        assertTrue(VersionMath.isNewer("0.3.0-beta.1", "0.2.0-beta.1"))
        assertFalse(VersionMath.isNewer("0.2.0-beta.1", "0.3.0-beta.1"))
        assertFalse(VersionMath.isNewer("0.3.0-alpha.9", "0.3.0-beta.1"))
    }

    @Test fun semverIdentifierOrdering() {
        // alpha < alpha.1, numeric identifiers are lower than alphanumeric identifiers.
        assertTrue(VersionMath.isNewer("1.0.0-alpha.1", "1.0.0-alpha"))
        assertTrue(VersionMath.isNewer("1.0.0-alpha", "1.0.0-1"))
        assertTrue(VersionMath.isNewer("1.0.0-beta.2", "1.0.0-beta.1.9"))
    }

    @Test fun malformedTagsAreRejectedInsteadOfTreatedAsUpdates() {
        for (bad in listOf("", "latest", "0.3", "0.3.0.1", "0.3.0-", "0.3.0-beta..1", "x.y.z")) {
            assertNull("expected invalid: $bad", VersionMath.compare(bad, "0.3.0-beta.1"))
            assertFalse(VersionMath.isNewer(bad, "0.3.0-beta.1"))
        }
        assertFalse(VersionMath.isNewer("0.3.0-beta.1", "not-a-version"))
    }
}
