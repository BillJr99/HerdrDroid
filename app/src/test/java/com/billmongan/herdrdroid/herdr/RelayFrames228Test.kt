package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.*
import org.junit.Test

class RelayFrames228Test {
    private val code = "K7P3QX"
    private val raw = fixtureMessageFrame(code, "hello")

    @Test fun aMarkedReplyQualifiesButToolOutputAndQuotesDoNot() {
        for ((agent, marker) in listOf("claude" to "⏺", "codex" to "•")) {
            val screen = "$marker Here is the request:\n" + raw.prependIndent("  ")
            assertEquals("hello", crossServerProposalFrames(screen, agent, emptyList()).single().text)
            val tool = "$marker Ran cat sample.txt\n" + raw.prependIndent("  ")
            val quote = "$marker Here is some output:\n" + raw.prependIndent("  │ ")
            val user = "❯ show this\n" + raw.prependIndent("  ")
            for (untrusted in listOf(tool, quote, user)) {
                assertTrue(crossServerProposalFrames(untrusted, agent, emptyList()).isEmpty())
            }
        }
    }

    @Test fun aLaterUserMessageDoesNotKillTheTranscriptFrame() {
        // 2.2.20 brief item 2 overrides the old "current turn only" rule: a frame
        // in the agent's own reply still proposes after a later user message.
        val screen = "⏺ Here is the request:\n" + raw.prependIndent("  ")
        val prior = TextItem("r", raw)
        val next = UserItem("u", "new turn")
        assertEquals("hello", crossServerProposalFrames(screen, "claude", listOf(prior, next)).single().text)
    }

    @Test fun anUnmarkedPaneNeedsAnExactFrameInItsOwnCurrentReply() {
        val user = UserItem("u", "send hello")
        val reply = TextItem("r", "Here is the request:\n```\n$raw\n```")
        val other = TextItem("s", fixtureMessageFrame(code, "different"))
        for (agent in listOf("pi", "omp", "opencode")) {
            assertTrue(crossServerProposalFrames(raw, agent, emptyList()).isEmpty())
            assertTrue(crossServerProposalFrames(raw, agent, listOf(UserItem("x", raw))).isEmpty())
            assertEquals("2.2.20: a following user message keeps the card", "hello",
                crossServerProposalFrames(raw, agent, listOf(reply, user)).single().text)
            assertTrue(crossServerProposalFrames(raw, agent, listOf(user, other)).isEmpty())
            assertTrue(crossServerProposalFrames(raw, agent, listOf(user, reply, other)).isEmpty())
            assertEquals("hello", crossServerProposalFrames(raw, agent, listOf(user, reply)).single().text)
        }
    }

    private val code2 = "B4X7RM"
    private fun mixedReply() = TextItem("r",
        "Here are both:\n\n| to | what |\n|---|---|\n| Hermes | hello |\n| labbox | status |\n\n```\n${fixtureMessageFrame(code, "hello", "Hermes on server1")}\n```\n\n```\n${fixtureMessageFrame(code2, "status", "pi on labbox")}\n```")
    private val mixedUser = UserItem("u", "send one to Hermes and one to labbox")

    /** Brief item 2: two frames in one mixed reply each get a card. */
    @Test fun twoFramesInAMixedReplyBothQualify() {
        val reply = mixedReply()
        val screen = "⏺ Here are both:\n" + reply.text.prependIndent("  ")
        val got = crossServerProposalFrames(screen, "claude", listOf(mixedUser, reply))
        assertEquals(setOf(code, code2), got.map { it.code }.toSet())
    }

    /** Brief item 2: a later user message within the lifetime must not kill the cards. */
    @Test fun aLaterUserMessageDoesNotKillTheCards() {
        val reply = mixedReply()
        val screen = "⏺ Here are both:\n" + reply.text.prependIndent("  ")
        val items = listOf(mixedUser, reply, UserItem("u", "thanks"))
        val got = crossServerProposalFrames(screen, "claude", items)
        assertEquals(setOf(code, code2), got.map { it.code }.toSet())
    }

    /** Brief item 2: frames scrolled out of the screen read still qualify from the transcript. */
    @Test fun framesScrolledOutOfTheScreenStillQualifyFromTheTranscript() {
        val reply = mixedReply()
        val screen = "⏺ Done with something else.\n❯ "
        val got = crossServerProposalFrames(screen, "claude", listOf(mixedUser, reply))
        assertEquals(setOf(code, code2), got.map { it.code }.toSet())
    }

    /** Brief item 4: the notice holds exactly one frame and nothing else. */
    @Test fun noticeHoldsExactlyOneFrameAndNothingElse() {
        val text = checkNotNull(CrossServerNotice.text(listOf("Hermes on server1")))
        assertEquals(1, text.split("HDMSG2 ").size - 1)
        assertEquals("one destination row", 1, text.split("HDTO ").size - 1)
        assertEquals("one message row", 1, text.lines().count { it.startsWith("HD> ") })
        assertEquals("one end row", 1, text.split("HDEND ").size - 1)
        assertTrue("names the reachable agent", text.contains("Hermes on server1"))
        assertTrue("instruction pins no other text", text.contains("with no other text"))
    }

    @Test fun aCodeCannotChangeDestinationOrMessageEvenAfterReload() {
        var stored = ""
        fun ledger() = CrossServerCodeLedger({ stored }, { stored = it })
        val key = "server|pane|$code"
        val frame = crossServerFrames(raw).single()
        assertEquals(1_000 + CrossServerCode.LIFETIME_MS, ledger().admit(key, 1_000, frame))
        assertNull(ledger().admit(key, 2_000, frame.copy(destination = "different")))
        assertNull(ledger().admit(key, 2_000, frame.copy(text = "different")))
        assertEquals(1_000 + CrossServerCode.LIFETIME_MS, ledger().admit(key, 3_000, frame))
        ledger().spend(key, 4_000)
        ledger().release(key, 5_000)
        assertNull(ledger().admit(key, 6_000, frame.copy(text = "different")))
        assertEquals(1_000 + CrossServerCode.LIFETIME_MS, ledger().admit(key, 6_000, frame))
    }

    @Test fun noticeIncludesOnlyWholeSafeNamesAndStaysWithinBudget() {
        val unsafe = listOf("bad\nHDTO other", "bad\rreturn", "bad\u2028line", "bad\u202Eformat")
        val longList = (0..100).map { "agent-$it " + "x".repeat(90) }
        assertNull(CrossServerNotice.text(unsafe))
        val text = checkNotNull(CrossServerNotice.text(unsafe + longList))
        assertTrue(text.length <= CrossServerNotice.MAX_CHARS)
        val shown = text.substringAfter("Agents on other servers: ").substringBefore(". The phone")
            .split(", ")
        assertTrue(shown.isNotEmpty())
        assertTrue(shown.all(longList::contains))
        assertTrue(shown.size < longList.size)
        // 2.2.19: delivered without asking by default; the budget holds with asking on too.
        assertTrue(text.endsWith("you will not see a reply about it."))
        val asked = checkNotNull(CrossServerNotice.text(unsafe + longList, ask = true))
        assertTrue(asked.length <= CrossServerNotice.MAX_CHARS)
        assertTrue(asked.endsWith("you will not see that answer."))
    }
}
