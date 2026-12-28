package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * security-c9995f3f25 @5417: a tabbed OpenCode form's custom row was preselected by its digit,
 * which belongs to another choice. The selected key now comes from the highlighted choice, so the
 * custom row answers with the custom-answer key.
 */
class OpenCodeFormSelectedKey237Test {
    private val options = listOf(
        Choice("SQLite", "1", pressEnter = false),
        Choice("Postgres", "2", pressEnter = false),
        Choice("Type your own answer", "opencode:form-custom", pressEnter = false),
    )

    @Test fun theCustomRowUsesItsOwnKeyNotItsDigit() {
        assertEquals("opencode:form-custom", opencodeFormSelectedKey(options, 2))
    }

    @Test fun aNumberedRowStillUsesItsDigit() {
        assertEquals("1", opencodeFormSelectedKey(options, 0))
        assertEquals("2", opencodeFormSelectedKey(options, 1))
    }

    @Test fun aNumberedAnswerIsReachableFromTheCustomRow() {
        val p = Prompt("Database?", options, selected = opencodeFormSelectedKey(options, 2), openCodeForm = true)
        assertEquals(listOf("up", "enter"), menuKeys(p, options[1]))
        assertEquals(listOf("up", "up", "enter"), menuKeys(p, options[0]))
        org.junit.Assert.assertNull(menuKeys(p, options[2]))
    }
}
