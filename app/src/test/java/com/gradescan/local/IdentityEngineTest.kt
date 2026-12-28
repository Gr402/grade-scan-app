package com.gradescan.local

import com.gradescan.local.domain.identity.IdentityEngine
import com.gradescan.local.domain.identity.RosterIndex
import com.gradescan.local.domain.identity.RosterIndex.Companion.withinOneEdit
import com.gradescan.local.domain.model.IdentityState
import com.gradescan.local.domain.model.ParsedFields
import com.gradescan.local.domain.model.RosterStudent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityEngineTest {
    private val s1 = RosterStudent("s1", "cA", "测试一班", "张三", "张三", "00012345", "00012345", 2)
    private val s2 = RosterStudent("s2", "cA", "测试一班", "李四", "李四", "20260102", "20260102", 3)
    private val s3 = RosterStudent("s3", "cB", "测试二班", "张三", "张三", "20260303", "20260303", 4)
    private val s4 = RosterStudent("s4", "cA", "测试一班", "李未", "李未", "20260404", "20260404", 5)
    private val s5 = RosterStudent("s5", "cB", "测试二班", "李末", "李末", "20260505", "20260505", 6)
    private val s6 = RosterStudent("s6", "cA", "测试一班", "王五", "王五", null, null, 7)
    private val s7 = RosterStudent("s7", "cB", "测试二班", "赵六", "赵六", "20260707", "20260707", 8)
    private val roster = RosterIndex(listOf(s1, s2, s3, s4, s5, s6, s7))

    private fun engine() = IdentityEngine(roster)

    @Test fun uniqueExactNameSingleFrameIsReadyImmediately() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "李四"), 0)
        assertEquals(IdentityState.READY, a.state)
        assertEquals("s2", a.resolvedStudentId)
        val c = a.candidates.single()
        assertEquals(1, c.exactNameFrames)
        assertEquals(0, c.idExactFrames)
        assertEquals(0, c.classExactFrames)
    }

    @Test fun continuedScanningUpgradesCrossEvidenceWithoutDelayingEntry() {
        val e = engine()
        assertTrue(e.observe(ParsedFields(name = "李四"), 0).resolvedStudentId == "s2")
        val a2 = e.observe(ParsedFields(name = "李四", studentNumber = "20260102", className = "测试一班"), 280)
        assertEquals(IdentityState.READY, a2.state)
        assertEquals("s2", a2.resolvedStudentId)
        val c = a2.candidates.single()
        assertEquals(2, c.exactNameFrames)
        assertEquals(1, c.idExactFrames)
        assertEquals(1, c.classExactFrames)
        assertTrue(c.ready)
    }

    @Test fun studentNumberOrClassAloneCannotActivateIdentity() {
        assertEquals(IdentityState.UNMATCHED, engine().observe(ParsedFields(studentNumber = "20260102"), 0).state)
        assertEquals(IdentityState.UNMATCHED, engine().observe(ParsedFields(className = "测试一班"), 0).state)
        assertEquals(IdentityState.IDLE, engine().observe(ParsedFields(), 0).state)
    }

    @Test fun classNameCorroboratesUniqueNameButMissingClassDoesNotConflict() {
        val e = engine()
        var a = e.observe(ParsedFields(name = "李四", className = "测试一班"), 0)
        assertEquals(IdentityState.READY, a.state)
        assertEquals(1, a.candidates.single().classExactFrames)
        // Missing/garbled class is unknown, not a contradiction.
        a = e.observe(ParsedFields(name = "李四", className = ""), 400)
        assertEquals(IdentityState.READY, a.state)
        a = e.observe(ParsedFields(name = "李四", className = "一个不存在的班级"), 700)
        assertEquals(IdentityState.READY, a.state)
    }

    @Test fun hardConflictBetweenExactNameAndNumberBlocksBinding() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "李四", studentNumber = "20260707"), 0)
        assertEquals(IdentityState.CONFLICT, a.state)
        assertNull(a.resolvedStudentId)
        assertTrue(a.candidates.any { it.conflictFrames > 0 })
    }

    @Test fun hardConflictBetweenExactNameAndClassBlocksBinding() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "李四", className = "测试二班"), 0)
        assertEquals(IdentityState.CONFLICT, a.state)
        assertNull(a.resolvedStudentId)
    }

    @Test fun conflictingStrongFieldsResolveAfterTheyAgeOut() {
        val e = engine()
        assertEquals(IdentityState.CONFLICT, e.observe(ParsedFields(name = "李四", studentNumber = "20260707"), 0).state)
        val a = e.observe(ParsedFields(name = "李四", studentNumber = "20260102"), 3000)
        assertEquals(IdentityState.READY, a.state)
        assertEquals("s2", a.resolvedStudentId)
    }

    @Test fun sameNameNeverReadyOnNameAloneEvenAcrossManyFrames() {
        val e = engine()
        var a = e.observe(ParsedFields(name = "张三"), 0)
        assertEquals(IdentityState.TENTATIVE, a.state)
        assertNull(a.resolvedStudentId)
        assertEquals(2, a.candidates.size)
        for (i in 1..5) a = e.observe(ParsedFields(name = "张三"), i * 300L)
        assertEquals(IdentityState.TENTATIVE, a.state)
        assertNull(a.resolvedStudentId)
        assertTrue(a.candidates.none { it.ready })
    }

    @Test fun sameNameRequiresUniqueExactStudentNumberAndResolvesToThatCandidate() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "张三", studentNumber = "20260303"), 0)
        assertEquals(IdentityState.READY, a.state)
        assertEquals("s3", a.resolvedStudentId)
        val s3c = a.candidates.first { it.student.studentId == "s3" }
        assertTrue(s3c.ready)
        assertEquals(1, s3c.idExactFrames)
        val s1c = a.candidates.first { it.student.studentId == "s1" }
        assertFalse(s1c.ready)
        assertTrue(s1c.conflictFrames > 0)
    }

    @Test fun sameNameClassNameOnlyNarrowsButStaysManual() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "张三", className = "测试二班"), 0)
        assertEquals(IdentityState.TENTATIVE, a.state)
        assertNull(a.resolvedStudentId)
        assertTrue(a.candidates.none { it.ready })
    }

    @Test fun sameNameWithNumberPointingElsewhereIsConflict() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "张三", studentNumber = "20260102"), 0)
        assertEquals(IdentityState.CONFLICT, a.state)
        assertNull(a.resolvedStudentId)
    }

    @Test fun identicalNameAndNumberForTwoRosterRowsRemainsAmbiguous() {
        val duplicate = listOf(s1, s1.copy(studentId = "s1b", sourceRow = 9))
        val e = IdentityEngine(RosterIndex(duplicate))
        val a = e.observe(ParsedFields(name = "张三", studentNumber = "00012345"), 0)
        assertNull(a.resolvedStudentId)
        assertTrue(a.state == IdentityState.TENTATIVE || a.state == IdentityState.CONFLICT)
        assertTrue(a.candidates.none { it.ready })
    }

    @Test fun glyphSimilarNameIsNeverAutoEvenWithExactIdAndClass() {
        // Roster does not contain the observed glyph-similar name "李末"; only 李未 exists.
        val e = IdentityEngine(RosterIndex(listOf(s1, s2, s3, s4, s6, s7)))
        val a = e.observe(ParsedFields(name = "李末", studentNumber = "20260404", className = "测试一班"), 0)
        assertEquals(IdentityState.TENTATIVE, a.state)
        assertNull(a.resolvedStudentId)
        val c = a.candidates.firstOrNull { it.student.studentId == "s4" }
        assertTrue(c != null)
        assertTrue(c!!.nearNameFrames >= 1)
        assertFalse(c.ready)
    }

    @Test fun exactSimilarNameAndConflictingIdIsConflictNotSilentChoice() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "李末", studentNumber = "20260404"), 0)
        assertEquals(IdentityState.CONFLICT, a.state)
        assertNull(a.resolvedStudentId)
    }

    @Test fun missingFieldsDoNotClearEvidenceDuringJitter() {
        val e = engine()
        assertEquals("s2", e.observe(ParsedFields(name = "李四"), 0).resolvedStudentId)
        // Brief OCR miss: no usable name is returned, but prior evidence is retained.
        assertEquals(IdentityState.IDLE, e.observe(ParsedFields(), 200).state)
        val a = e.observe(ParsedFields(name = "李四"), 500)
        assertEquals(IdentityState.READY, a.state)
        assertEquals("s2", a.resolvedStudentId)
        assertEquals(2, a.candidates.single().exactNameFrames)
    }

    @Test fun studentWithoutRealNumberNeverInventsOne() {
        val e = engine()
        val a = e.observe(ParsedFields(name = "王五"), 0)
        assertEquals(IdentityState.READY, a.state)
        assertNull(a.candidates.single().student.normalizedStudentNumber)
        val bad = e.observe(ParsedFields(name = "王五", studentNumber = "12345678"), 200)
        // The roster has no real number for this student, so the observed number is unverifiable.
        assertEquals("s6", bad.resolvedStudentId)
        assertNull(bad.candidates.single().student.normalizedStudentNumber)
    }

    @Test fun withinOneEditIsStrict() {
        assertTrue(withinOneEdit("李未", "李末"))
        assertTrue(withinOneEdit("李未", "李未未"))
        assertFalse(withinOneEdit("李未", "李末末"))
        assertFalse(withinOneEdit("张三", "李四"))
        assertFalse(withinOneEdit("张三", "张三丰丰"))
    }
}
