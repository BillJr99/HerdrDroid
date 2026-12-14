package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFixture2217Test {
    @Test fun reportRemovesIdentifiersFromBothReadsAndKeepsTheQuestion() {
        val file = screenFixture("claude", "sampleuser@samplebox /home/sampleuser/work\nAllow this action?",
            "sampleuser on samplebox, user@example.com\n~/private/file", listOf("sampleuser", "samplebox"), 0)
        assertEquals("claude-19700101-0000.txt", file.fileName)
        for (value in listOf("sampleuser", "samplebox", "/home/", "example.com", "private/file")) {
            assertFalse(value, file.text.contains(value))
        }
        assertTrue(file.text.contains("Allow this action?"))
        assertTrue(file.text.contains("Visible screen"))
        assertTrue(file.text.contains("Recent output"))
    }

    @Test fun unknownAgentIsNeverUsedAsAFilePath() {
        assertEquals("agent-19700101-0000.txt", screenFixture("../sampleuser", "", "", emptyList(), 0).fileName)
    }
}
