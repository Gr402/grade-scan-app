package com.gradescan.local

import com.gradescan.local.domain.identity.Normalizer
import com.gradescan.local.domain.model.GradeRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizerAndGradeRulesTest {
    @Test fun nameNormalizationKeepsLettersAndDigits() {
        assertEquals("张三", Normalizer.normalizeName(" 张 三 "))
        assertEquals("阿依古丽买买提", Normalizer.normalizeName("阿依古丽·买买提"))
        assertEquals("李末", Normalizer.normalizeName("李末："))
        assertEquals("", Normalizer.normalizeName("  "))
    }

    @Test fun studentNumberPreservesLeadingZerosAndRejectsNonDigits() {
        assertEquals("00012345", Normalizer.normalizeStudentNumber(" 00012345 "))
        assertEquals("20260101", Normalizer.normalizeStudentNumber("２０２６０１０１"))
        assertEquals("20260101", Normalizer.normalizeStudentNumber("20260101.0"))
        assertNull(Normalizer.normalizeStudentNumber("2026A01"))
        assertNull(Normalizer.normalizeStudentNumber(""))
        // Never silently maps 8↔6 or fabricates digits.
        assertNull(Normalizer.normalizeStudentNumber("2026O101"))
    }

    @Test fun classNameNormalizationHandlesFullWidthAndSpaces() {
        assertEquals(
            Normalizer.normalizeClassName("26安全技术与管理1班（3+2）"),
            Normalizer.normalizeClassName("26安全技术与管理1班(3+2)"),
        )
        assertEquals("班级a", Normalizer.normalizeClassName(" 班 级 A "))
    }

    @Test fun stableIdsAreDeterministicAndScoped() {
        val a = Normalizer.stableId("student", "x")
        val b = Normalizer.stableId("student", "x")
        val c = Normalizer.stableId("student", "y")
        val d = Normalizer.stableId("other", "x")
        assertEquals(a, b)
        assertTrue(a != c && a != d)
        assertTrue(a != "x")
    }

    @Test fun gradeDraftValidation() {
        assertEquals(null, GradeRules.parseDraft("").getOrThrow())
        assertEquals(0, GradeRules.parseDraft("0").getOrThrow())
        assertEquals(84, GradeRules.parseDraft("84").getOrThrow())
        assertEquals(100, GradeRules.parseDraft("100").getOrThrow())
        assertTrue(GradeRules.parseDraft("101").isFailure)
        assertTrue(GradeRules.parseDraft("-1").isFailure)
        assertTrue(GradeRules.parseDraft("8.5").isFailure)
        assertTrue(GradeRules.parseDraft("abc").isFailure)
        assertTrue(GradeRules.parseDraft("0001").isFailure)
    }

    @Test fun keypadBuildsOnlyValidGrades() {
        assertEquals("8", GradeRules.appendDigit("", '8'))
        assertEquals("88", GradeRules.appendDigit("8", '8'))
        assertNull(GradeRules.appendDigit("88", '0'))
        assertEquals("100", GradeRules.appendDigit("10", '0'))
        assertNull(GradeRules.appendDigit("99", '9'))
        assertEquals("5", GradeRules.appendDigit("0", '5'))
        assertNull(GradeRules.appendDigit("", 'x'))
        assertEquals("8", GradeRules.backspace("88"))
        assertEquals("", GradeRules.backspace("8"))
    }

    @Test fun nullAndZeroAreDifferentGrades() {
        assertTrue(GradeRules.isValidStored(null))
        assertTrue(GradeRules.isValidStored(0))
        assertFalse(GradeRules.isValidStored(101))
        assertFalse(GradeRules.isValidStored(-1))
    }
}
