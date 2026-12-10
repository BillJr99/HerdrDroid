package com.billmongan.herdrdroid.board

import org.junit.Assert.assertEquals
import org.junit.Test

class BoardCountLabel2217Test {
    @Test fun boardCountLabelReturnsCorrectSingularPluralForms() {
        assertEquals("1 card", boardCountLabel(1, "card"))
        assertEquals("0 cards", boardCountLabel(0, "card"))
        assertEquals("3 cards", boardCountLabel(3, "card"))
        assertEquals("1 task", boardCountLabel(1, "task"))
        assertEquals("2 tasks", boardCountLabel(2, "task"))
        assertEquals("0 tasks", boardCountLabel(0, "task"))
    }
}