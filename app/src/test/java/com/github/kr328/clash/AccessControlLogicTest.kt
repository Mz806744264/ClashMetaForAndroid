package com.github.kr328.clash

import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.util.AccessControlLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessControlLogicTest {
    @Test
    fun checkInAcceptAllSwitchesToAcceptSelected() {
        assertEquals(
            AccessControlMode.AcceptSelected,
            AccessControlLogic.modeAfterCheck(AccessControlMode.AcceptAll)
        )
    }

    @Test
    fun checkKeepsOtherModes() {
        assertEquals(
            AccessControlMode.AcceptSelected,
            AccessControlLogic.modeAfterCheck(AccessControlMode.AcceptSelected)
        )
        assertEquals(
            AccessControlMode.DenySelected,
            AccessControlLogic.modeAfterCheck(AccessControlMode.DenySelected)
        )
    }

    @Test
    fun modeOnlyChangeCountsAsChanged() {
        assertTrue(
            AccessControlLogic.hasChanged(
                AccessControlMode.AcceptAll,
                AccessControlMode.AcceptSelected,
                setOf("com.example.a"),
                setOf("com.example.a")
            )
        )
    }

    @Test
    fun packagesOnlyChangeCountsAsChanged() {
        assertTrue(
            AccessControlLogic.hasChanged(
                AccessControlMode.AcceptSelected,
                AccessControlMode.AcceptSelected,
                setOf("com.example.a"),
                setOf("com.example.a", "com.example.b")
            )
        )
    }

    @Test
    fun noChangeDoesNotRestart() {
        assertFalse(
            AccessControlLogic.hasChanged(
                AccessControlMode.AcceptSelected,
                AccessControlMode.AcceptSelected,
                setOf("com.example.a"),
                setOf("com.example.a")
            )
        )
    }
}
