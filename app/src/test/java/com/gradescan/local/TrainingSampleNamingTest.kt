package com.gradescan.local

import com.gradescan.local.domain.training.TrainingSampleNaming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingSampleNamingTest {
    @Test
    fun sampleIdContainsUtcAndSequence() {
        assertEquals("sample_1798358000000_3", TrainingSampleNaming.sampleId(1798358000000L, 3L))
    }

    @Test
    fun groupKeyIsStableSixteenHexCharsAndDoesNotLeakWorkspaceId() {
        val workspace = "c538798d-e7f9-3876-a322-7caee6477fb5"
        val a = TrainingSampleNaming.groupKey(workspace)
        val b = TrainingSampleNaming.groupKey(workspace)
        assertEquals(a, b)
        assertEquals(16, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
        assertFalse(a.contains("c538798d"))
        assertFalse(workspace.contains(a))
    }

    @Test
    fun differentWorkspacesProduceDifferentGroupKeys() {
        assertNotEquals(TrainingSampleNaming.groupKey("ws-A"), TrainingSampleNaming.groupKey("ws-B"))
    }
}
