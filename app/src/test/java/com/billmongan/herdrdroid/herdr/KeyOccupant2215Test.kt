package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04: "Clicking background says not sent the pane changed or something like that please fix
 * in 2.2.15 that is a made up blocker"). The key's occupant check ([sameKeyOccupant], [bindKey], [withKeyRebind]) on
 * `herdr pane get` records captured live from herdr 0.9.x: Claude Code 2.1.337 running `! sleep 300` in the
 * foreground and after Ctrl+B (one background shell), and a plain shell pane before and during a foreground job
 * started in another folder, where herdr's `foreground_cwd` follows the job (the title's user and host are
 * replaced). The old check ([sameOccupant], the card's) compared that folder and the agent session, so the same
 * agent reading differently in either was refused as "the pane changed".
 */
class KeyOccupant2215Test {
    private fun json(name: String): JSONObject =
        JSONObject(checkNotNull(javaClass.getResource("/panes/occupant-2215/$name.pane.json")).readText())
            .getJSONObject("result").getJSONObject("pane")

    /** A Herdr whose computer answers `pane get` with [answers] in turn (an exception: the read failed). */
    private class Seam(val answers: MutableList<Any>) : Herdr.Commands {
        override val connection: Any? = Any()
        var gets = 0
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            check(command.contains("'pane' 'get'")) { command }
            gets++
            return when (val a = answers.removeAt(0)) {
                is JSONObject -> ExecResult(0, JSONObject().put("result", JSONObject().put("pane", a)).toString(), "")
                else -> ExecResult(1, "", "timed out")
            }
        }
    }

    private fun herdr(seam: Seam) =
        Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, seam)

    private fun paneOf(p: JSONObject): Pane {
        val seam = Seam(mutableListOf(p))
        return runBlocking { checkNotNull(herdr(seam).boundOccupant(p.getString("pane_id"), seam.connection!!)).first }
    }

    private val foreground = json("claude-bang-foreground")
    private val backgrounded = json("claude-bg-shell")

    @Test fun finalListingPropagatesCancellationAndLinkLoss() = runBlocking {
        for (failure in listOf(kotlinx.coroutines.CancellationException("cancelled"),
            com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("disconnected")))) {
            val seam = Seam(mutableListOf("fail"))
            val result = runCatching {
                herdr(seam).bindKey("w2:pV1", seam.connection!!, paneOf(foreground), attempts = 1) { throw failure }
            }
            assertEquals(failure, result.exceptionOrNull())
        }
    }

    @Test fun theCapturedClaudeBeforeAndAfterCtrlBIsTheSameOccupant() {
        val a = paneOf(foreground)
        val b = paneOf(backgrounded)
        assertEquals("claude", a.agent)
        assertTrue(sameKeyOccupant(a, b))
        assertTrue(sameOccupant(a, b))
    }

    @Test fun herdrsForegroundFolderFollowsAForegroundJob() {
        val idle = json("shell-idle")
        val job = json("shell-fg-job")
        assertEquals(idle.getString("cwd"), job.getString("cwd"))
        assertNotEquals(idle.getString("foreground_cwd"), job.getString("foreground_cwd"))
        assertNotEquals(cardOccupantDigest(idle), cardOccupantDigest(job))
        assertNotEquals(paneOf(idle).cwd, paneOf(job).cwd)
    }

    /** The false refusal: the same Claude, read with its job's folder, a new session or after a pane move. */
    @Test fun theSameClaudeInAnotherFolderSessionOrTabIsStillTheSameKeyOccupant() {
        val was = paneOf(foreground)
        val variants = listOf(
            JSONObject(foreground.toString()).put("foreground_cwd", "/tmp"),
            JSONObject(foreground.toString()).put("agent_session",
                JSONObject(foreground.getJSONObject("agent_session").toString()).put("value", "0f6b1a52-6c0e-4d8e-9f3e-2b7a4c1d9e08")),
            JSONObject(foreground.toString()).apply { remove("agent_session") },
            JSONObject(foreground.toString()).put("tab_id", "w2:tZZ"),
        )
        for ((i, v) in variants.withIndex()) {
            val now = paneOf(v)
            assertFalse("case $i: the card's check refuses it", sameOccupant(was, now))
            assertTrue("case $i: the key's check does not", sameKeyOccupant(was, now))
        }
    }

    /** 2.2.15 integration: one rule with the refusal policy's A-guard (2): only another agent is a change, not a new terminal. */
    @Test fun anotherAgentIsAChangeButANewTerminalOfTheSameAgentIsNot() {
        val was = paneOf(foreground)
        assertFalse(sameKeyOccupant(was, paneOf(JSONObject(foreground.toString()).put("agent", "codex").also {
            it.getJSONObject("agent_session").put("agent", "codex")
        })))
        val restarted = paneOf(JSONObject(foreground.toString()).put("terminal_id", "term_0000000000000001"))
        assertTrue(sameKeyOccupant(was, restarted))
        assertEquals(sameHarness(was, restarted), sameKeyOccupant(was, restarted))
        // A pane with no agent (a plain shell) is never a key's occupant.
        assertFalse(sameKeyOccupant(paneOf(json("shell-idle")), paneOf(json("shell-idle"))))
    }

    @Test fun bindingReadsAgainAfterAFailedReadAndRefusesOnlyAnotherAgent() = runBlocking {
        val was = paneOf(foreground)
        val moved = JSONObject(foreground.toString()).put("foreground_cwd", "/tmp")
        val seam = Seam(mutableListOf("fail", "fail", moved))
        val b = herdr(seam).bindKey("w2:pV1", seam.connection!!, was, pauseMs = 1)
        assertTrue(b.toString(), b is KeyBind.Bound)
        assertEquals(cardOccupantDigest(moved), (b as KeyBind.Bound).digest)
        assertEquals(3, seam.gets)

        // Another agent on one read and the same Claude on the next: the two-read rule binds.
        val flicker = Seam(mutableListOf(JSONObject(foreground.toString()).put("agent", "codex"), foreground))
        assertTrue(herdr(flicker).bindKey("w2:pV1", flicker.connection!!, was, pauseMs = 1) is KeyBind.Bound)
        assertEquals(2, flicker.gets)
        // Another agent on two reads refuses, with what each read saw for the dialog.
        val codex = JSONObject(foreground.toString()).put("agent", "codex")
        val other = Seam(mutableListOf(codex, codex, foreground))
        val refused = herdr(other).bindKey("w2:pV1", other.connection!!, was, pauseMs = 1) as KeyBind.Refused
        assertEquals(KEY_OTHER_AGENT, refused.why)
        assertEquals(3, refused.readings.size)
        assertTrue(refused.readings.toString(), refused.readings.drop(1).all { "codex" in it })
        assertEquals("another agent refuses on the second read", 2, other.gets)

        val failing = Seam(mutableListOf("fail", "fail", "fail"))
        assertEquals(KeyBind.Refused(KEY_UNREAD), herdr(failing).bindKey("w2:pV1", failing.connection!!, was, pauseMs = 1))

        val scrolled = JSONObject(foreground.toString()).put("scroll", JSONObject().put("offset_from_bottom", 4))
        val stays = Seam(mutableListOf(scrolled, scrolled, scrolled))
        assertEquals(KeyBind.Refused(KEY_SCROLLED), herdr(stays).bindKey("w2:pV1", stays.connection!!, was, pauseMs = 1))
        val returns = Seam(mutableListOf(scrolled, foreground))
        assertTrue(herdr(returns).bindKey("w2:pV1", returns.connection!!, was, pauseMs = 1) is KeyBind.Bound)
    }

    @Test fun theComputersRefusalIsRetriedWithAFreshDigestOnlyForTheSameAgent() = runBlocking {
        val was = paneOf(foreground)
        val bound = KeyBind.Bound(was, cardOccupantDigest(foreground))
        val moved = JSONObject(foreground.toString()).put("foreground_cwd", "/tmp")
        val seam = Seam(mutableListOf(moved))
        val digests = mutableListOf<String>()
        val went = herdr(seam).withKeyRebind("w2:pV1", seam.connection!!, bound, pauseMs = 1) { d ->
            digests += d
            if (d != cardOccupantDigest(moved)) throw OccupantChanged()
            true
        }
        assertTrue(went)
        assertEquals(listOf(cardOccupantDigest(foreground), cardOccupantDigest(moved)), digests)

        val codex = JSONObject(foreground.toString()).put("agent", "codex")
        val replaced = Seam(mutableListOf(codex, codex))
        var tries = 0
        val thrown = runCatching {
            herdr(replaced).withKeyRebind("w2:pV1", replaced.connection!!, bound, pauseMs = 1) { _ -> tries++; throw OccupantChanged() }
        }.exceptionOrNull()
        assertTrue(thrown is OccupantChanged)
        assertEquals("no retry for another agent", 1, tries)

        val flapping = Seam(mutableListOf(foreground, foreground, foreground))
        var sent = 0
        val gaveUp = runCatching {
            herdr(flapping).withKeyRebind("w2:pV1", flapping.connection!!, bound, pauseMs = 1) { _ -> sent++; throw OccupantChanged() }
        }.exceptionOrNull()
        // Final review round 2 (codex R1-5): every rebind found the same Claude, so this is no replacement: the
        // unread refusal (Try again), never OccupantChanged.
        assertTrue("$gaveUp", gaveUp is KeyRebindRefused)
        assertEquals(KEY_UNREAD, (gaveUp as KeyRebindRefused).refused.why)
        assertEquals(Backgrounder.Outcome.UNREADABLE, keyBindOutcome(gaveUp.refused))
        assertEquals("one try and two retries", 3, sent)
    }

    /**
     * Final review round 2 (codex R1-5): the first bind's two reads disagree (codex, then grok): a third read decides,
     * and only two reads that agree on one other harness refuse as another agent.
     */
    @Test fun twoDisagreeingReadsTakeAThirdBeforeAnyReplacement() = runBlocking {
        val was = paneOf(foreground)
        val codex = JSONObject(foreground.toString()).put("agent", "codex")
        val grok = JSONObject(foreground.toString()).put("agent", "grok")
        // codex, grok, then the same Claude: bound on the third read.
        val back = Seam(mutableListOf(codex, grok, foreground))
        assertTrue(herdr(back).bindKey("w2:pV1", back.connection!!, was, pauseMs = 1) is KeyBind.Bound)
        assertEquals(3, back.gets)
        // codex, grok, grok: two reads agree on grok: another agent.
        val agree = Seam(mutableListOf(codex, grok, grok))
        val r = herdr(agree).bindKey("w2:pV1", agree.connection!!, was, pauseMs = 1) as KeyBind.Refused
        assertEquals(KEY_OTHER_AGENT, r.why)
        assertEquals(Backgrounder.Outcome.TARGET_CHANGED, keyBindOutcome(r))
        // codex, grok, then a failed read: never confirmed, so unread (with what was read), not replaced.
        val never = Seam(mutableListOf(codex, grok, "fail"))
        val n = herdr(never).bindKey("w2:pV1", never.connection!!, was, pauseMs = 1) as KeyBind.Refused
        assertEquals(KEY_UNREAD, n.why)
        assertEquals(3, n.readings.size)
        assertEquals(Backgrounder.Outcome.UNREADABLE, keyBindOutcome(n))
    }

    /** 2.2.15 integration (to-do d): a pane gone from the computer's list says so, not "couldn't be read". */
    @Test fun aPaneGoneFromTheListIsSaidAsGone() = runBlocking {
        val was = paneOf(foreground)
        val gone = Seam(mutableListOf("fail", "fail", "fail"))
        var listReads = 0
        val b = herdr(gone).bindKey("w2:pV1", gone.connection!!, was, pauseMs = 1, listed = { listReads++; false })
        assertEquals(KeyBind.Refused(PANE_NOT_LISTED), b)
        assertEquals("the list is read again once", 1, listReads)
        assertEquals(Backgrounder.Outcome.NOT_LISTED, keyBindOutcome(b))
        // Still listed (or the list could not be read): the pane could not be read.
        val unread = Seam(mutableListOf("fail", "fail", "fail"))
        assertEquals(KeyBind.Refused(KEY_UNREAD), herdr(unread).bindKey("w2:pV1", unread.connection!!, was, pauseMs = 1, listed = { true }))
        val unknown = Seam(mutableListOf("fail", "fail", "fail"))
        assertEquals(KeyBind.Refused(KEY_UNREAD), herdr(unknown).bindKey("w2:pV1", unknown.connection!!, was, pauseMs = 1, listed = { null }))
    }

    /** 2.2.15 integration (to-do d): a scrolled pane in the Background flow is said as scrolled, never as unreadable. */
    @Test fun aScrolledPaneIsSaidAsScrolledInTheBackgroundFlow() = runBlocking {
        val was = paneOf(foreground)
        val scrolled = JSONObject(foreground.toString()).put("scroll", JSONObject().put("offset_from_bottom", 4))
        val stays = Seam(mutableListOf(scrolled, scrolled, scrolled))
        val b = herdr(stays).bindKey("w2:pV1", stays.connection!!, was, pauseMs = 1, listed = { true })
        assertEquals(KeyBind.Refused(KEY_SCROLLED), b)
        assertEquals(Backgrounder.Outcome.SCROLLED, keyBindOutcome(b))
        val text = checkNotNull(backgroundOutcomeText(keyBindOutcome(b), "Grok"))
        assertTrue(text, "scrolled back" in text)
        assertFalse(text, "couldn't be read" in text)
    }

    /**
     * Final review of 2.2.15 (codex finding 5): the computer refused the digest (the same harness restarted) and the
     * rebind's fresh reads then failed, showed a scrolled pane, or disagreed. Each keeps its own reason; only two reads
     * that agree on one other harness are a replacement.
     */
    @Test fun aRebindThatCannotReadKeepsItsReasonAndNeverClaimsAReplacement() = runBlocking {
        val was = paneOf(foreground)
        val bound = KeyBind.Bound(was, cardOccupantDigest(foreground))
        suspend fun rebind(vararg answers: Any): Throwable? {
            val seam = Seam(answers.toMutableList())
            return runCatching {
                herdr(seam).withKeyRebind("w2:pV1", seam.connection!!, bound, pauseMs = 1) { _ -> throw OccupantChanged() }
            }.exceptionOrNull()
        }
        // Reads that fail: unread, not replaced.
        val unread = rebind("fail", "fail", "fail")
        assertTrue("$unread", unread is KeyRebindRefused)
        assertEquals(KEY_UNREAD, (unread as KeyRebindRefused).refused.why)
        assertEquals(Backgrounder.Outcome.UNREADABLE, keyBindOutcome(unread.refused))
        // A pane scrolled back on every read: scrolled, not replaced.
        val scrolled = JSONObject(foreground.toString()).put("scroll", JSONObject().put("offset_from_bottom", 4))
        val s = rebind(scrolled, scrolled, scrolled)
        assertTrue("$s", s is KeyRebindRefused)
        assertEquals(KEY_SCROLLED, (s as KeyRebindRefused).refused.why)
        assertEquals(Backgrounder.Outcome.SCROLLED, keyBindOutcome(s.refused))
        // One read of another harness, then failures: one read is no proof.
        val codex = JSONObject(foreground.toString()).put("agent", "codex")
        val once = rebind(codex, "fail", "fail")
        assertTrue("$once", once is KeyRebindRefused)
        assertEquals(KEY_UNREAD, (once as KeyRebindRefused).refused.why)
        // Two reads that disagree (codex, then grok): not a confirmed replacement either.
        val grok = JSONObject(foreground.toString()).put("agent", "grok")
        val disagree = rebind(codex, grok)
        assertTrue("$disagree", disagree is KeyRebindRefused)
        assertEquals(KEY_UNREAD, (disagree as KeyRebindRefused).refused.why)
        assertEquals("both readings kept for the dialog", 3, disagree.refused.readings.size)
        // Two reads that agree on codex: the replacement, as before.
        assertTrue(rebind(codex, codex) is OccupantChanged)
    }
}
