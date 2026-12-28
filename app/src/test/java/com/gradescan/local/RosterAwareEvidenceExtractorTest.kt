package com.gradescan.local

import com.gradescan.local.domain.identity.IdentityEngine
import com.gradescan.local.domain.identity.RosterIndex
import com.gradescan.local.domain.model.IdentityState
import com.gradescan.local.domain.model.ParsedFields
import com.gradescan.local.domain.model.RosterStudent
import com.gradescan.local.domain.ocr.IdentityFieldParser
import com.gradescan.local.domain.ocr.RosterAwareEvidenceExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RosterAwareEvidenceExtractorTest {
    private val c1 = "26新能源汽车检测与维修技术5班"
    private val c2 = "26汽车检测与维修技术5班"
    private val c3 = "26新能源汽车检测与维修技术6班"
    private val c4 = "26安全技术与管理5班"
    private val roster = RosterIndex(
        listOf(
            RosterStudent("s1", "c1", c1, "赵明", "赵明", "20260001", "20260001", 2),
            RosterStudent("s2", "c1", c1, "钱芳", "钱芳", "20260002", "20260002", 3),
            RosterStudent("s3", "c2", c2, "孙悦", "孙悦", "20260003", "20260003", 4),
            RosterStudent("s4", "c3", c3, "周杰", "周杰", "20260004", "20260004", 5),
            RosterStudent("s5", "c4", c4, "吴桐", "吴桐", "20260005", "20260005", 6),
        )
    )

    @Test fun unlabelledSpacedHeaderRecoversNameAndAbbreviatedClass() {
        val raw = "江苏安全职业技术学院 新汽5班 赵明"
        val base = IdentityFieldParser.parse(raw)
        assertNull(base.name)
        val f = RosterAwareEvidenceExtractor.enrich(base, raw, roster)
        assertEquals("赵明", f.name)
        assertEquals(c1, f.className)
        assertNull(f.studentNumber)
        val a = IdentityEngine(roster).observe(f, 0)
        assertEquals(IdentityState.READY, a.state)
        assertEquals("s1", a.resolvedStudentId)
        assertEquals(1, a.candidates.single().classExactFrames)
    }

    @Test fun unlabelledConcatenatedHeaderWithoutSpacesStillRecoversExactName() {
        val raw = "江苏安全职业技术学院新汽5班赵明"
        val f = RosterAwareEvidenceExtractor.enrich(ParsedFields(), raw, roster)
        assertEquals("赵明", f.name)
        assertEquals(c1, f.className)
        assertEquals(IdentityState.READY, IdentityEngine(roster).observe(f, 0).state)
    }

    @Test fun missingNameLabelStillUsesUnlabelledRosterNameValue() {
        val raw = "班级：26新能源汽车检测与维修技术5班 学号：20260001 成绩：95 赵明"
        val base = IdentityFieldParser.parse(raw)
        assertEquals(c1, base.className)
        assertEquals("20260001", base.studentNumber)
        assertNull(base.name)
        val f = RosterAwareEvidenceExtractor.enrich(base, raw, roster)
        assertEquals("赵明", f.name)
        assertEquals("20260001", f.studentNumber)
        assertEquals(c1, f.className)
    }

    @Test fun labelledNameAlwaysWinsAndNoFuzzyNameGuessIsMade() {
        val labelled = IdentityFieldParser.parse("姓名：钱芳 班级：" + c1 + " 赵明")
        assertEquals("钱芳", labelled.name)
        val f = RosterAwareEvidenceExtractor.enrich(labelled, "姓名：钱芳 班级：$c1 赵明", roster)
        assertEquals("钱芳", f.name)

        val nearButNotRoster = RosterAwareEvidenceExtractor.enrich(ParsedFields(), "新汽5班 赵朋", roster)
        assertNull(nearButNotRoster.name) // no pinyin/fuzzy replacement; manual path still available
    }

    @Test fun ambiguousAbbreviationDoesNotBecomeClassEvidence() {
        // 汽车5班 is subsequence of both c1 (新[能]源汽车…) and c2 (汽车…): must stay unresolved.
        assertNull(RosterAwareEvidenceExtractor.extractClassAlias("汽车5班", roster))
        // 新汽5班 uniquely fits c1 because it must contain 新 then 汽.
        assertEquals(c1, RosterAwareEvidenceExtractor.extractClassAlias("新汽5班", roster))
        // Different class number must never match (新汽5班 only; c3 is 6班).
        assertNull(RosterAwareEvidenceExtractor.extractClassAlias("新汽7班", roster))
        assertNull(RosterAwareEvidenceExtractor.extractClassAlias("5班", roster))
    }

    @Test fun multipleDifferentRosterNamesInOneFrameAreNotSilentlyChosen() {
        assertNull(RosterAwareEvidenceExtractor.enrich(ParsedFields(), "赵明 钱芳", roster).name)
    }

    @Test fun fullyLabelledHeaderStillResolvesClassNameWithoutAliasRegression() {
        val raw = "姓名：赵明 班级：26新能源汽车检测与维修技术5班 学号：20260001"
        val base = IdentityFieldParser.parse(raw)
        val f = RosterAwareEvidenceExtractor.enrich(base, raw, roster)
        assertEquals(base, f)
    }
}
