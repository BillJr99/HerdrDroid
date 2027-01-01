package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.adviceForProse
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
 * repeated across turns with automated [FROM:...] messages, task notifications, and hook context in between.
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

    @Test fun `long summary with recommendation before numbered list extracts items 1 through 6 and tables`() {
        val q = TextQuestion.of(LONG_SUMMARY, "claude")
        assertNotNull(q)
        assertEquals(QUESTION, q!!.question)
        assertEquals(listOf("Yes", "No"), q.choices.map { it.label })
        assertTrue(q.waits)
        assertEquals("Yes", q.recommended)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), q.items.map { it.number })
        assertFalse("item 7 was not named in 1 through 6", q.items.any { it.number == 7 })
        assertEquals(2, q.tables.size)
        assertTrue(q.tables[0].contains("Build server"))
        assertTrue(q.tables[1].contains("Unit tests"))
    }

    @Test fun `yes-no question containing or inside a clause still offers Yes and No and parses 1 to 3 and 5`() {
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
        assertEquals(listOf(1, 2, 3, 5), q.items.map { it.number })
    }

    @Test fun `itemReply formats yes and no selections in plain text`() {
        val items = listOf(1, 2, 3, 4, 5, 6).map { TextQuestion.NumberedItem(it, "Item $it") }
        assertEquals("Yes to 1 through 6.", TextQuestion.itemReply(items, setOf(1, 2, 3, 4, 5, 6)))
        assertEquals("No to 1 through 6.", TextQuestion.itemReply(items, emptySet()))
        assertEquals("Yes to 1, 2, and 4; no to 3, 5, and 6.", TextQuestion.itemReply(items, setOf(1, 2, 4)))
        assertEquals("Yes to 1 and 3; no to 2, 4, 5, and 6.", TextQuestion.itemReply(items, setOf(1, 3)))
    }

    @Test fun `compacted coordinator session with FROM, task notification, and hook context stays open and keeps items`() {
        val log = listOf(
            UserItem("u0", "This session is being continued from a previous conversation that ran out of context."),
            UserItem("u1", "[FROM:worker-a] DONE build-check"),
            TextItem("t1", LONG_SUMMARY, ends = true),
            UserItem("u2", "[FROM:worker-b] REVIEW green"),
            UserItem("u3", "<task-notification><status>completed</status></task-notification>"),
            UserItem("u4", "SessionStart hook additional context: keep working"),
            UserItem("u5", "UserPromptSubmit hook context: reminder"),
            TextItem("t2", FOLLOW_UP, ends = true),
        )
        val open = TextQuestion.openInLog(log, over = true, agent = "claude")
        assertNotNull("compacted session with automated messages should stay open", open)
        assertEquals(QUESTION, open!!.question.question)
        assertTrue(open.question.waits)
        assertEquals("items from earlier turn carried onto repeated question", listOf(1, 2, 3, 4, 5, 6), open.question.items.map { it.number })
        assertEquals("tables from earlier turn carried onto repeated question", 2, open.question.tables.size)

        // Real user answer ends it.
        val answered = TextQuestion.openInLog(log + UserItem("u6", "Yes to 1 through 6."), over = true, agent = "claude")
        assertNull("real user message ends the open question", answered)
    }

    @Test fun `screen showing only end of long message after FROM line still waits for user`() {
        val screen = """
            ❯ [FROM:worker-b] REVIEW green
            ● Morning summary done.
            ────────────────────────
            My decisions 1 to 6 from the summary are still open:

            $QUESTION
            ✻ Baked for 46s
            ────────────────────────────────────────
            ❯ 
            ────────────────────────────────────────
              ⏵⏵ auto mode on
        """.trimIndent()
        val q = TextQuestion.onScreen(screen, "claude")
        assertNotNull(q)
        assertEquals(QUESTION, q!!.question)
        assertTrue("automated [FROM:...] scrolled above should not mark question forAgent", q.waits)
        assertEquals(listOf("Yes", "No"), q.choices.map { it.label })

        val withHook = screen + "\n❯ SessionStart hook additional context: check board\n"
        assertFalse("hook context on screen is not a user answer", TextQuestion.answeredOnScreen(withHook, "claude", q))
        val withUser = screen + "\n❯ Yes, go ahead\n"
        assertTrue("real user reply on screen answers it", TextQuestion.answeredOnScreen(withUser, "claude", q))
    }

    @Test fun `multi-paragraph message starting with blockquote still parses trailing question`() {
        val msg = "> Note from earlier turn.\n\n$QUESTION"
        val q = TextQuestion.of(msg, "claude")
        assertNotNull("blockquote at top of message must not kill trailing question", q)
        assertEquals(QUESTION, q!!.question)
    }

    @Test fun `adviceForProse accepts the written question for coordinator recommendations`() {
        val q = checkNotNull(TextQuestion.of(LONG_SUMMARY, "claude"))
        val pane = Pane("p1", "claude", "w1", "claude", Status.IDLE, "", "/work")
        val advice = adviceForProse("s1", pane, q, mark = "t1")
        assertEquals(1, advice.size)
        assertEquals(QUESTION, advice.single().question)
        assertEquals(listOf("Yes", "No"), advice.single().options)
    }

    @Test fun `negatives produce no false waiting cards`() {
        // Question inside a blockquote
        assertNull("quote only", TextQuestion.of("> $QUESTION", "claude"))
        // Question inside a fenced code block
        assertNull("code block", TextQuestion.of("```text\n$QUESTION\n```", "claude"))
        // Rhetorical questions
        assertNull("rhetorical", TextQuestion.of("The build broke again. Who knows?", "claude"))
        assertNull("rhetorical right", TextQuestion.of("That was fast. Right?", "claude"))
        // Question to another agent / person
        assertNull("agent mail", TextQuestion.of("[FROM:worker-a] Should I merge this?", "claude"))
        assertNull("labeled for someone else", TextQuestion.of("The question for Dana: should we merge this?", "claude"))
        assertNull(
            "fresh agent-only worker session",
            TextQuestion.openInLog(listOf(UserItem("u1", "[FROM:north] dig the beds"), TextItem("t1", "Want me to plant the beans?", ends = true)), true, "claude"),
        )
        // Answered by the user
        assertNull(
            "answered in log",
            TextQuestion.openInLog(listOf(UserItem("u1", "start"), TextItem("t1", LONG_SUMMARY, ends = true), UserItem("u2", "Yes")), true, "claude"),
        )
        // Courtesy closing ("Any questions?")
        val courtesy = TextQuestion.of("All checks are green. Any questions?", "claude")
        assertTrue("Any questions? must not wait", courtesy == null || !courtesy.waits)
    }
}
