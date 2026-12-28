package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.32: which agents take a message into the running turn, and which text may go there. */
class SteerNow2232Test {
    @Test fun onlyAgentsWithASteerPathSteer() {
        val steer = listOf("claude", "codex", "pi", "omp", "copilot", "kiro", "vibe", "muse", "freehand", "hermes", "opencode", "opencode-demo")
        val wait = listOf("grok", "agy", "junie", "somebody-new", "", null)
        assertEquals(steer, (steer + wait).filter { steersWhileWorking(it) })
    }

    @Test fun commandsWaitAndPathsAndTextSteer() {
        for (text in listOf("look at this", "two\nlines", "/home/demo/notes.txt has it", "Attached file: /home/demo/a.png")) assertTrue(text, steerableText("claude", text))
        for (text in listOf("/compact", " /model opus", "!ls", "! ls")) assertFalse(text, steerableText("claude", text))
        assertFalse(steerableText("codex", "\$skill do it"))
        assertTrue(steerableText("pi", "\$5 is the price"))
    }
}
