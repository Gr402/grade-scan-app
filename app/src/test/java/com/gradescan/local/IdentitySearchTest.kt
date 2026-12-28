package com.gradescan.local

import com.gradescan.local.domain.identity.IdentitySearch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentitySearchTest {
    private val name = "于爽"
    private val className = "26新能源汽车检测与维修技术4班"
    private val number = "26212438"

    private fun match(query: String, n: String = name, c: String = className, s: String? = number) =
        IdentitySearch.matches(query, n, c, s)

    @Test
    fun blankQueryMatchesEveryone() {
        assertTrue(match(""))
        assertTrue(match("   "))
    }

    @Test
    fun partialNameMatchesWithOrWithoutSpacesAndPunctuation() {
        assertTrue(match("于"))
        assertTrue(match("于爽"))
        assertTrue(match("于 爽"))
        assertTrue(match(" 于·爽 "))
        assertFalse(match("于爽爽"))
    }

    @Test
    fun partialStudentNumberMatchesIncludingFullWidthDigits() {
        assertTrue(match("2621"))
        assertTrue(match("2438"))
        assertTrue(match("２６２１")) // full-width digits -> NFKC
        assertTrue(match("２６２１２４３８"))
        assertFalse(match("26212439"))
    }

    @Test
    fun leadingZerosInStudentNumberStaySignificant() {
        assertTrue(match("0012", n = "张三", c = "一班", s = "001234"))
        assertTrue(match("001234", n = "张三", c = "一班", s = "001234"))
        assertTrue(match("1234", n = "张三", c = "一班", s = "001234"))
        assertFalse(match("00012", n = "张三", c = "一班", s = "001234"))
        assertFalse(match("0012"))
    }

    @Test
    fun classKeywordAndFullClassMatch() {
        assertTrue(match("4班"))
        assertTrue(match("新能源"))
        assertTrue(match("新能源汽车检测与维修技术4班"))
        assertTrue(match("技术 4班"))
        assertFalse(match("5班"))
        assertFalse(match("汽修"))
    }

    @Test
    fun missingStudentNumberDoesNotCrashOrMatchNumbers() {
        assertTrue(match("于爽", n = name, c = className, s = null))
        assertTrue(match("4班", n = name, c = className, s = null))
        assertFalse(match("2621", n = name, c = className, s = null))
    }

    @Test
    fun punctuationOnlyQueryDoesNotTurnIntoMatchEverything() {
        // normalizeName strips punctuation; without a class-name match it must not match all.
        assertFalse(match("--", n = name, c = "五年制会计班", s = number))
        // A dash that is part of the class name still matches via normalized class comparison.
        assertTrue(match("五年制-会计", n = name, c = "五年制-会计班", s = number))
    }
}
