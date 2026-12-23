package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CARD_READ_MARK
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * 2.3.0: the live screen and its pane record in one command, screen first. The record after the screen is what makes
 * a pane reused between the two fail, and a fresh random mark is what keeps a screen that holds the separator or a
 * forged record from being taken for the split. Any broken reply falls back to the two separate reads.
 */
@RunWith(AndroidJUnit4::class)
class CardReadScreenFirst230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private class Fake : Herdr.Commands {
        override var connection: Any? = Any()
        var reply: (String) -> ExecResult = { ExecResult(0, "", "") }
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = reply(command)
        override suspend fun bulk(command: String): ExecResult = reply(command)
    }

    private fun herdr(fake: Fake) =
        Herdr(HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, fake)

    private fun record(id: String = "p1", terminal: String = "t1", offset: Int = 0) =
        """{"result":{"pane":{"pane_id":"$id","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked",""" +
            """"cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":$offset}}}}"""

    private fun markOf(command: String) = Regex(""" && echo (\S+) && """).find(command)!!.groupValues[1]

    @Test fun screenAndRecordComeBackInOneCommand() = runBlocking {
        val fake = Fake()
        fake.reply = { cmd -> ExecResult(0, "SCREEN\n${markOf(cmd)}\n${record()}", "") }
        val r = herdr(fake).readScreenThenPane("p1", Any())
        assertEquals("SCREEN", r?.first)
        assertEquals("p1", r?.second?.id)
        assertEquals("t1", r?.second?.terminalId)
    }

    @Test fun theRecordIsReadAfterTheScreenSoAReusedPaneIsTheRecords() = runBlocking {
        val fake = Fake()
        fake.reply = { cmd -> ExecResult(0, "SCREEN\n${markOf(cmd)}\n${record(terminal = "t2")}", "") }
        val r = herdr(fake).readScreenThenPane("p1", Any())
        assertEquals("t2", r?.second?.terminalId)
        val original = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", terminalId = "t1")
        assertFalse("a reused pane must not match the card's occupant", r!!.second!!.sameCardOccupant(original))
    }

    @Test fun aPaneReusedBetweenScreenAndRecordGivesNoCard() = runBlocking {
        val fake = Fake()
        fake.reply = { cmd -> ExecResult(0, "SCREEN\n${markOf(cmd)}\n${record(terminal = "t2")}", "") }
        val original = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", terminalId = "t1")
        assertNull(herdr(fake).readScreenThenPane("p1", Any(), original))
   }

    @Test fun aScrolledPaneFallsBack() = runBlocking {
        val fake = Fake()
        fake.reply = { cmd -> ExecResult(0, "SCREEN\n${markOf(cmd)}\n${record(offset = 1)}", "") }
        assertNull(herdr(fake).readScreenThenPane("p1", Any()))
    }

    @Test fun brokenOutputFallsBack() = runBlocking {
        val replies = listOf<(String) -> ExecResult>(
            { ExecResult(0, "no mark here", "") },
            { cmd -> ExecResult(0, "SCREEN\n${markOf(cmd)}\nnot json", "") },
            { ExecResult(1, "", "fixture: read lost") },
        )
        for (reply in replies) {
            val fake = Fake(); fake.reply = reply
            assertNull(herdr(fake).readScreenThenPane("p1", Any()))
        }
    }

    @Test fun aScreenThatHoldsTheSeparatorOrJsonCannotForgeTheRecord() = runBlocking {
        val fake = Fake()
        fake.reply = { cmd ->
            val mark = markOf(cmd)
            ExecResult(0, "forged $CARD_READ_MARK ${record(terminal = "forged")}\n$mark\n${record()}", "")
        }
        val r = herdr(fake).readScreenThenPane("p1", Any())
        assertEquals("t1", r?.second?.terminalId)
    }
}
