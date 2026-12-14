package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TerminalTarget228Test {
    private val selected = Pane("w1:p2", "w1:t2", "w1", "claude", Status.NEEDS_YOU, "", "/fixture",
        sessionId = "session-a", terminalId = "terminal-a")
    private val moved = selected.copy(id = "w2:p9", tabId = "w2:t9", workspaceId = "w2")
    private val replacement = selected.copy(terminalId = "terminal-b")

    private fun json(p: Pane) = """{"pane_id":"${p.id}","tab_id":"${p.tabId}","workspace_id":"${p.workspaceId}","agent":"claude","cwd":"/fixture","terminal_id":"${p.terminalId}","agent_session":{"agent":"claude","kind":"id","value":"${p.sessionId}"},"scroll":{"offset_from_bottom":17}}"""
    private fun missing(id: String) = ExecResult(1, "", """{"error":{"code":"pane_not_found","message":"pane $id not found"},"id":"cli:request"}""")

    private inner class Remote : Herdr.Commands {
        override var connection: Any = Any()
        var panes = listOf(selected)
        var beforeWrite: (String) -> ExecResult = { ExecResult(0, OCCUPANT_PASSED_MARK, "") }
        var afterLookup: () -> Unit = {}
        var unwrappedRead: (() -> ExecResult)? = null
        val sends = mutableListOf<String>()
        var lists = 0
        var reads = 0
        val client = Herdr(HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null }),
            "/fixture/herdr", Backend.TUI, null, this)

        override suspend fun bulk(command: String): ExecResult = error(command)

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            assertSame(connection, expectedConnection)
            if ("@@herdrdroid-tabs@@" in command) {
                lists++
                val tabs = panes.map { it.tabId }.distinct().joinToString(",") { "{\"tab_id\":\"$it\",\"label\":\"tab\"}" }
                return ExecResult(0, """{"result":{"panes":[${panes.joinToString { json(it) }}]}}
                |@@herdrdroid-tabs@@ 0
                |{"result":{"tabs":[$tabs]}}
                """.trimMargin(), "")
            }
            if (command.endsWith("'pane' 'list'")) {
                lists++
                return ExecResult(0, """{"result":{"panes":[${panes.joinToString { json(it) }}]}}""", "")
            }
            if (command.contains("'pane' 'get'")) {
                val id = command.substringAfter("'pane' 'get' '").substringBefore("'")
                val pane = panes.singleOrNull { it.id == id } ?: return missing(id)
                afterLookup()
                return ExecResult(0, """{"result":{"pane":${json(pane)}}}""", "")
            }
            if (command.contains("'pane' 'read'")) {
                reads++
                val id = command.substringAfter("'pane' 'read' '").substringBefore("'")
                if ("'--source' 'recent-unwrapped' '--lines' '200' '--format' 'ansi'" in command) {
                    return checkNotNull(unwrappedRead)()
                }
                return if (panes.any { it.id == id }) ExecResult(0, "Current question", "") else missing(id)
            }
            assertTrue(command, " && echo $OCCUPANT_PASSED_MARK && " in command)
            val id = command.substringAfterLast("'pane' 'send-keys' '").substringBefore("'")
            assertTrue(command.endsWith("'down'"))
            sends += id
            return beforeWrite(id)
        }
    }

    @Test fun aReusedPublicIdPaintsOnlyTheVerifiedOriginalTerminal() = runBlocking {
        val remote = Remote().apply { panes = listOf(replacement, moved) }
        val read = mutableListOf<String>()
        val (target, text) = remote.client.readTerminalFrame(selected, remote.connection) { pane ->
            read += pane.id
            "original screen"
        }
        assertEquals(listOf(moved.id), read)
        assertEquals(moved.id, target.id)
        assertEquals("original screen", text)
        remote.client.sendTerminalKeys(target, listOf("down"), remote.connection) { true }
        assertEquals(listOf(moved.id), remote.sends)
    }

    @Test fun anOccupantChangedDuringReadCanNeverSupplyAPaintedFrame() = runBlocking {
        val remote = Remote()
        val failure = runCatching {
            remote.client.readTerminalFrame(selected, remote.connection) {
                remote.panes = listOf(replacement)
                "replacement screen"
            }
        }.exceptionOrNull()
        assertTrue(failure is HerdrError)
        assertTrue(remote.sends.isEmpty())
    }

    @Test fun unwrappedChatIsReadOnlyAndNeverChangesTheRawFrame() = runBlocking {
        val remote = Remote().apply {
            unwrappedRead = { ExecResult(0, "\u001b[32mReply continued\u001b[0m\nintended new line", "") }
        }
        val (_, reads) = remote.client.readTerminalFrame(selected, remote.connection) { pane ->
            val raw = remote.client.read(pane.id, preserveGlyphs = true, expectedConnection = remote.connection)
            raw to remote.client.readUnwrappedChat(pane.id, 200, remote.connection)
        }
        assertEquals("Current question", reads.first)
        assertEquals("Reply continued\nintended new line", reads.second)
        assertEquals(2, remote.reads)
        assertTrue(remote.sends.isEmpty())

        remote.unwrappedRead = { ExecResult(2, "", "recent-unwrapped unsupported") }
        assertNull(remote.client.readUnwrappedChat(selected.id, 200, remote.connection))
        assertTrue(remote.sends.isEmpty())
    }

    @Test fun anOccupantChangedDuringTheLogicalReadCannotSupplyAFrame() = runBlocking {
        val remote = Remote().apply {
            unwrappedRead = {
                panes = listOf(replacement)
                ExecResult(0, "output from a replacement terminal", "")
            }
        }
        val failed = runCatching {
            remote.client.readTerminalFrame(selected, remote.connection) { pane ->
                remote.client.readUnwrappedChat(pane.id, 200, remote.connection)
            }
        }.exceptionOrNull()
        assertTrue(failed is HerdrError)
        assertTrue(remote.sends.isEmpty())
    }

    @Test fun theWritePermitRefusesAVisitChangeAtAdmission() = runBlocking {
        val remote = Remote()
        var validations = 0
        val failure = runCatching {
            remote.client.sendTerminalKeys(selected, listOf("down"), remote.connection) { ++validations < 3 }
        }.exceptionOrNull()
        assertTrue(failure is WriteRevoked)
        assertTrue(remote.sends.isEmpty())
    }

    @Test fun terminalKeysResolveAwayFromAReusedPaneId() = runBlocking {
        val remote = Remote().apply { panes = listOf(replacement, moved) }
        remote.client.sendTerminalKeys(selected, listOf("down"), remote.connection) { true }
        assertEquals(listOf(moved.id), remote.sends)
        assertEquals(1, remote.lists)
    }

    @Test fun explicitLookupFailureAtSendRetriesOnlyOnceOnTheSameTerminal() = runBlocking {
        val remote = Remote()
        remote.beforeWrite = { id ->
            if (id == selected.id) {
                remote.panes = listOf(replacement, moved)
                missing(id).let { result -> result.copy(out = "$OCCUPANT_PASSED_MARK${'\n'}${result.err}", err = "fixture warning") }
            } else ExecResult(0, OCCUPANT_PASSED_MARK, "")
        }
        remote.client.sendTerminalKeys(selected, listOf("down"), remote.connection) { true }
        assertEquals(listOf(selected.id, moved.id), remote.sends)
        assertEquals(1, remote.lists)
    }

    @Test fun ambiguousDeliveryAndChangedConnectionNeverRetry() = runBlocking {
        val ambiguous = Remote().apply { beforeWrite = { ExecResult(1, OCCUPANT_PASSED_MARK, "pane send failed") } }
        assertTrue(runCatching {
            ambiguous.client.sendTerminalKeys(selected, listOf("down"), ambiguous.connection) { true }
        }.exceptionOrNull() is DeliveryUncertain)
        assertEquals(listOf(selected.id), ambiguous.sends)
        assertEquals(0, ambiguous.lists)

        val reconnected = Remote()
        reconnected.afterLookup = { reconnected.connection = Any() }
        assertTrue(runCatching {
            reconnected.client.sendTerminalKeys(selected, listOf("down"), reconnected.connection) { true }
        }.exceptionOrNull() is HerdrError)
        assertTrue(reconnected.sends.isEmpty())
    }

    @Test fun paneRecoveryRequiresExactlyOneUnchangedTerminalAndPromotesNoReplacement() = runBlocking {
        val remote = Remote().apply { panes = listOf(replacement, moved, moved.copy(id = "w2:p8")) }
        assertTrue(runCatching { remote.client.resolveTerminalPane(selected, remote.connection) }.exceptionOrNull() is HerdrError)
        remote.panes = listOf(replacement, moved.copy(sessionId = "session-b"))
        assertTrue(runCatching { remote.client.resolveTerminalPane(selected, remote.connection) }.exceptionOrNull() is HerdrError)
        assertTrue(remote.sends.isEmpty())
    }

    @Test fun anExplicitMissingReadDoesNotRetryTheStalePublicId() = runBlocking {
        val remote = Remote().apply { panes = listOf(moved) }
        val failure = runCatching {
            recoverPaneRead(
                recent = { remote.client.read(selected.id, expectedConnection = remote.connection) },
                visible = { error("must re-resolve instead of rereading the stale ID") },
                shortRecent = { error("must re-resolve instead of rereading the stale ID") },
                stopOnMissing = selected.id,
            )
        }.exceptionOrNull() as HerdrError
        assertTrue(failure.isMissingPane(selected.id))
        val live = remote.client.resolveTerminalPane(selected, remote.connection)
        assertEquals("Current question", remote.client.read(live.id, expectedConnection = remote.connection))
        assertEquals(2, remote.reads)
    }

    @Test fun stepPermitPreservesAdmissionPinAndAllowsSingleRebind() = runBlocking {
        val r1 = Remote()
        var validations = 0
        val step1 = StepPermit()
        val f1 = runCatching {
            r1.client.sendTerminalInput(selected, r1.connection, { ++validations < 3 }, listOf("down"), step = step1)
        }.exceptionOrNull()
        assertTrue(f1 is WriteRevoked)
        assertTrue(r1.sends.isEmpty())
        assertFalse(step1.admitted)

        val r2 = Remote()
        val step2 = StepPermit()
        r2.beforeWrite = { id ->
            if (id == selected.id) {
                r2.panes = listOf(replacement, moved)
                missing(id).let { result -> result.copy(out = "$OCCUPANT_PASSED_MARK${'\n'}${result.err}", err = "fixture warning") }
            } else ExecResult(0, OCCUPANT_PASSED_MARK, "")
        }
        r2.client.sendTerminalInput(selected, r2.connection, { true }, listOf("down"), step = step2)
        assertEquals(listOf(selected.id, moved.id), r2.sends)
        assertEquals(1, r2.lists)
        assertTrue(step2.admitted)
        assertFalse(step2.revoked)

        val r3 = Remote()
        val step3 = StepPermit()
        r3.beforeWrite = { id ->
            r3.panes = listOf(replacement, moved)
            step3.revoke()
            missing(id).let { result -> result.copy(out = "$OCCUPANT_PASSED_MARK${'\n'}${result.err}", err = "fixture warning") }
        }
        val f3 = runCatching {
            r3.client.sendTerminalInput(selected, r3.connection, { true }, listOf("down"), step = step3)
        }.exceptionOrNull()
        assertTrue(f3 is WriteRevoked)
        assertTrue(step3.admitted)
        assertTrue(step3.revoked)
        assertEquals(listOf(selected.id), r3.sends)
    }
}
