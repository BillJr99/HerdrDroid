package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hd-written-question-0101: long summary ending in a written question naming numbered items,
 * repeated across turns with automated [FROM:...] messages in between.
 */
class WrittenQuestion2324Test {
    companion object {
        const val QUESTION =
            "May I go ahead with 1 through 6: run the installer on the build machine, rename the slides repository, " +
                "have an agent write the change for you to install, and publish the changes to the first drafts, " +
                "the reading responses and the title?"

        val LONG_SUMMARY = """
            ## Morning Summary

            | Area | Status |
            | --- | --- |
            | Build server | Waiting |
            | Slides repo | Ready |

            | Check | Result |
            | --- | --- |
            | Unit tests | Green |
            | Lint | Green |

            ## Decisions

            I recommend yes to 1 through 6:

            1. **Installer:** run the installer on the build machine
            2. **Slides:** rename the slides repository
            3. **Hook:** have an agent write the change for you to install
            4. **Drafts:** publish the changes to the first drafts
            5. **Reading:** publish the reading responses
            6. **Title:** publish the title change
            7. **Archive:** hold the old archive until next week

            $QUESTION
        """.trimIndent()

        val FOLLOW_UP = """
            My decisions 1 to 6 from the summary are still open:

            $QUESTION
        """.trimIndent()
    }

    @Test fun `long summary with recommendation before numbered list marks Yes recommended`() {
        val q = TextQuestion.of(LONG_SUMMARY, "claude")
        assertNotNull(q)
        assertEquals(QUESTION, q!!.question)
        assertEquals(listOf("Yes", "No"), q.choices.map { it.label })
        assertTrue(q.waits)
        assertEquals("Yes", q.recommended)
    }

    @Test fun `yes-no question containing or inside a clause still offers Yes and No`() {
        val msg = """
            1. **Installer:** run the installer or update the script
            2. **Slides:** rename the slides repository
            3. **Drafts:** publish the first drafts
            4. **Archive:** keep the archive
            5. **Title:** publish the title change

            May I go ahead with 1 to 3 and 5: run the installer or update the script, rename the slides repository, and publish the drafts and title?
        """.trimIndent()
        val q = TextQuestion.of(msg, "claude")
        assertNotNull(q)
        assertEquals(listOf("Yes", "No"), q!!.choices.map { it.label })
    }

    @Test fun `compacted coordinator session with only FROM messages after compaction still opens question`() {
        val log = listOf(
            UserItem("u0", "This session is being continued from a previous conversation that ran out of context."),
            UserItem("u1", "[FROM:worker-a] DONE build-check"),
            TextItem("t1", LONG_SUMMARY, ends = true),
            UserItem("u2", "[FROM:worker-b] REVIEW green"),
            TextItem("t2", FOLLOW_UP, ends = true),
        )
        val open = TextQuestion.openInLog(log, over = true, agent = "claude")
        assertNotNull("compacted session with [FROM:...] should not be treated as agent-only", open)
        assertEquals(QUESTION, open!!.question.question)
        assertTrue(open.question.waits)
    }

    @Test fun `screen showing only end of long message after FROM line still waits for user`() {
        val screen = """
            ❯ [FROM:worker-b] REVIEW green
            ● Morning summary done.
            ────────────────────────
            My decisions 1 to 6 from the summary are still open:

            $QUESTION
            ✻ Baked for 46s
            ────────────────────────
            ❯ 
        """.trimIndent()
        val q = TextQuestion.onScreen(screen, "claude")
        assertNotNull(q)
        assertEquals(QUESTION, q!!.question)
        assertTrue("automated [FROM:...] scrolled above should not mark question forAgent", q.waits)
        assertEquals(listOf("Yes", "No"), q.choices.map { it.label })
    }

    @Test fun `multi-paragraph message starting with blockquote or bullet still parses trailing question`() {
        val msg = "> Note from earlier turn.\n\n$QUESTION"
        val q = TextQuestion.of(msg, "claude")
        assertNotNull("blockquote at top of message must not kill trailing question", q)
        assertEquals(QUESTION, q!!.question)
    }
}
