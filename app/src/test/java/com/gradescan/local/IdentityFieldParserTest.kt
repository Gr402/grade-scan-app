package com.gradescan.local

import com.gradescan.local.domain.ocr.IdentityFieldParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IdentityFieldParserTest {
    @Test fun parsesInlineLabelledHeader() {
        val f = IdentityFieldParser.parse("2026学年期末试题\n姓名：张三  班级：26安全技术与管理1班（3+2）  学号：20260101  成绩：88")
        assertEquals("张三", f.name)
        assertEquals("26安全技术与管理1班（3+2）", f.className)
        assertEquals("20260101", f.studentNumber)
    }

    @Test fun toleratesSpacesFullWidthDigitsAndMissingColon() {
        val f = IdentityFieldParser.parse("姓 名 李 四 班 级 测试一班 学 号 ０００１２３４５")
        assertEquals("李四", f.name)
        assertEquals("测试一班", f.className)
        assertEquals("00012345", f.studentNumber)
    }

    @Test fun missingFieldsStayNullAndAreNotInvented() {
        val onlyName = IdentityFieldParser.parse("姓名：王五 成绩：95")
        assertEquals("王五", onlyName.name)
        assertNull(onlyName.className)
        assertNull(onlyName.studentNumber)
        val classOnly = IdentityFieldParser.parse("班级：测试二班")
        assertNull(classOnly.name)
        assertEquals("测试二班", classOnly.className)
        val empty = IdentityFieldParser.parse("   ")
        assertNull(empty.name)
        assertNull(empty.className)
        assertNull(empty.studentNumber)
    }

    @Test fun gradeColumnDigitsAreNeverUsedAsStudentNumber() {
        val f = IdentityFieldParser.parse("姓名：张三 学号： 成绩：88")
        assertEquals("张三", f.name)
        assertNull(f.studentNumber)
    }

    @Test fun invalidNameOrNumberRejectedWithoutDigitSubstitution() {
        val f = IdentityFieldParser.parse("姓名：张3 学号：2026O101")
        assertNull(f.name)
        assertNull(f.studentNumber)
        val shortNumber = IdentityFieldParser.parse("姓名：张三 学号：123")
        assertEquals("张三", shortNumber.name)
        assertNull(shortNumber.studentNumber)
    }

    @Test fun nameSeparatorCanonicalizedButRareNamesRemainLetters() {
        val f = IdentityFieldParser.parse("姓名：阿依古丽·买买提 学号：20261234")
        assertEquals("阿依古丽·买买提", f.name)
        assertEquals("20261234", f.studentNumber)
    }

    @Test fun twoLineLabelGridFallback() {
        val f = IdentityFieldParser.parse("姓名 班级 学号 成绩\n张三 测试一班 20260101 88")
        assertEquals("张三", f.name)
        assertEquals("测试一班", f.className)
        assertEquals("20260101", f.studentNumber)
    }

    @Test fun singleLabelOnOneLineValueOnNextLine() {
        val f = IdentityFieldParser.parse("姓名\n李四\n班级\n测试二班\n学号\n00012345")
        assertEquals("李四", f.name)
        assertEquals("测试二班", f.className)
        assertEquals("00012345", f.studentNumber)
    }
}
