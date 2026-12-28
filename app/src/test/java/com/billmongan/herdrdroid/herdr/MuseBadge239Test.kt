package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MuseBadge239Test {
    private fun screen(path: String) = checkNotNull(javaClass.getResource("/$path")).readText()
    private val blocked = Pane("p1", "tab", "w1", "muse", Status.NEEDS_YOU, "", "/work", scrollOffset = 0)
    private fun marked(text: String, pane: Pane = blocked) =
        markScreenNeedsYou(listOf(pane), mapOf(pane.id to text)).single()

    @Test fun toolWorkAndIdleComposerClearOnlyTheStaleBadge() {
        for ((path, status) in listOf("sim/working" to Status.WORKING, "live-1.4.24-busy/busy-empty" to Status.WORKING,
            "sim/idle" to Status.IDLE)) {
            val raw = screen("screens/muse/$path.ansi")
            assertEquals(path, status, marked(raw).goneOn)
            assertEquals(path, Status.NEEDS_YOU, marked(raw).sendStatus)
            assertEquals(path, status, marked(raw, blocked.copy(status = status)).status)
            assertNull(path, unreadWaitingCard("Muse", "muse", raw))
            assertNull(path, marked(raw, blocked.copy(scrollOffset = 1)).goneOn)
        }
    }

    @Test fun anOpenQuestionAboveTheEmptyBoxStillNeedsAnAnswer() {
        val question = screen("captures/hd2232-render/muse/two-q1.ansi")
        assertNull(marked(question).goneOn)
        assertEquals(Status.NEEDS_YOU, marked(question, blocked.copy(status = Status.WORKING)).status)
        assertNull(marked(screen("screens/muse/sim/approval.ansi")).goneOn)
        assertNull(marked(screen("screens/muse/sim/draft.ansi")).goneOn)
        assertNull(marked("❯").goneOn)
    }
}
