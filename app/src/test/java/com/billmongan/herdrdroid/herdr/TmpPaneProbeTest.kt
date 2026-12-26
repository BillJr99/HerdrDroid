package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * S3 probe slice (read-only): the pure parser for one `tmp_pane.py probe` reply (PLAN 4.1).
 * Fixtures use the exact shapes `op_probe` and `tmp_view` emit; a refusal or a malformed reply
 * gives null (unsupported/unknown, never an empty server), bad rows are dropped, nothing invented.
 */
class TmpPaneProbeTest {
    private val full = """{
      "ok": true, "launcher": true, "workspace": "w2",
      "agents": [
        {"name": "pi", "model_flag": true, "default_model": "llmproxy/flagship__free"},
        {"name": "omp", "model_flag": true, "default_model": null},
        {"name": "opencode", "model_flag": false, "default_model": null},
        {"name": "nomodel", "model_flag": null, "default_model": null, "unknown": true}
      ],
      "tmp": [
        {"label": "pi-tmp1", "tab": "w2:t101", "owner": "claude", "card": "-", "live": true},
        {"label": "omp-tmp2", "tab": "w2:t102", "owner": "bill", "card": "c1", "live": false}
      ]
    }"""

    @Test fun parsesActualProbeReply() {
        assertEquals(
            TmpProbe(
                launcher = true,
                agents = listOf(
                    TmpAgent("pi", true, "llmproxy/flagship__free"),
                    TmpAgent("omp", true, null),
                    TmpAgent("opencode", false, null),
                    TmpAgent("nomodel", null, null, unknown = true),
                ),
                workspace = "w2",
                tmp = listOf(
                    TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true),
                    TmpPaneEntry("omp-tmp2", "w2:t102", "bill", "c1", false),
                ),
            ),
            parseTmpProbe(full),
        )
    }

    @Test fun theServersPrivateAgentsAreRead() {
        val reply = """{"ok":true,"launcher":true,"agents":[],"tmp":[],"private":["opencode-private","",7]}"""
        assertEquals(listOf("opencode-private"), parseTmpProbe(reply.replace(""","",7""", ""))?.privateAgents)
        // An empty list is an answer; a missing or malformed one is not.
        assertEquals(emptyList<String>(), parseTmpProbe(reply.replace(""""opencode-private","",7""", ""))?.privateAgents)
        assertNull(parseTmpProbe(full)?.privateAgents)
        assertNull(parseTmpProbe(reply.replace(""","",7""", ",7"))?.privateAgents)
        assertNull(parseTmpProbe(reply.replace("""["opencode-private","",7]""", "\"opencode-private\""))?.privateAgents)
    }

    @Test fun privatePaneIdsSurviveRenamesAndMalformedListsFailClosed() {
        val reply = """{"ok":true,"agents":[],"tmp":[],"private":[],"private_panes":["p1"]}"""
        assertEquals(listOf("p1"), parseTmpProbe(reply)?.privatePanes)
        assertNull(parseTmpProbe(reply.replace("\"p1\"", "null")))
    }

    @Test fun refusalAndMalformedRepliesAreNull() {
        // The server's no-launcher refusal (exit 3) and every malformed shape: unknown, never empty.
        assertNull(parseTmpProbe("""{"ok":false,"phase":"probe","why":"no launcher"}"""))
        assertNull(parseTmpProbe(""))
        assertNull(parseTmpProbe("not json"))
        assertNull(parseTmpProbe("""{"ok":true,"launcher":true,"agents":[],"tmp":[]} trailing"""))
        assertNull(parseTmpProbe("""{"launcher":true,"agents":[],"tmp":[]}""")) // no ok
        assertNull(parseTmpProbe("""{"ok":true,"launcher":true,"tmp":[]}""")) // no agents array
        assertNull(parseTmpProbe("""{"ok":true,"launcher":true,"agents":[]}""")) // no tmp array
        assertNull(parseTmpProbe("""["not","an","object"]"""))
        assertNull(parseTmpProbe("x".repeat(TMP_STATUS_OUTPUT_LIMIT + 1)))
    }

    @Test fun probeWarningIsCarriedThroughVerbatim() {
        val warning = "the pane setup file sets no never_open list; only the built-in exclusions apply."
        val parsed = parseTmpProbe(
            """{"ok":true,"launcher":true,"agents":[],"workspace":null,"tmp":[],"warning":"$warning"}"""
        )
        assertEquals(warning, parsed?.warning)
        // A warning of the wrong type is ignored, never invented.
        assertNull(
            parseTmpProbe("""{"ok":true,"launcher":true,"agents":[],"workspace":null,"tmp":[],"warning":42}""")?.warning
        )
    }

    @Test fun emptyAgentsAndTmpAreListsNotNull() {
        assertEquals(
            TmpProbe(launcher = true, agents = emptyList(), workspace = null, tmp = emptyList()),
            parseTmpProbe("""{"ok":true,"launcher":true,"agents":[],"workspace":null,"tmp":[]}"""),
        )
    }

    @Test fun badAgentRowsAreDroppedAndTypesAreNeverCoerced() {
        val reply = """{"ok":true,"launcher":true,"workspace":"w2","agents":[
          {"name":"pi","model_flag":true,"default_model":"m1"},
          {"name":"","model_flag":true,"default_model":"m2"},
          {"model_flag":true,"default_model":"m3"},
          {"name":"omp","model_flag":"yes","default_model":42},
          {"name":"codex","model_flag":null,"default_model":null}
        ],"tmp":[]}"""
        assertEquals(
            listOf(
                TmpAgent("pi", true, "m1"),
                TmpAgent("omp", null, null),
                TmpAgent("codex", null, null),
            ),
            parseTmpProbe(reply)?.agents,
        )
    }

    @Test fun tmpRowsFollowTheStatusRules() {
        val reply = """{"ok":true,"launcher":true,"agents":[],"tmp":[
          {"label":"pi-tmp1","tab":"w2:t101","owner":"claude","card":"-","live":true},
          {"label":"pi","tab":"w2:t4","owner":"bill","card":"-","live":true},
          {"label":"pi-tmp2","tab":"","owner":"bill","card":"-","live":true},
          {"label":"pi-tmp3","tab":"w2:t103","owner":42,"card":null,"live":"yes"}
        ]}"""
        val probe = parseTmpProbe(reply)
        assertEquals(
            listOf(
                TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true),
                TmpPaneEntry("pi-tmp3", "w2:t103", "-", "-", false),
            ),
            probe?.tmp,
        )
        assertTrue(TmpPane.canCloseTmpPane(probe!!.tmp, "pi-tmp1", "w2:t101"))
    }

    @Test fun approvedAgentsExcludeNeverOfferedNames() {
        val probe = TmpProbe(
            true,
            listOf(
                TmpAgent("pi", true, "m1"),
                TmpAgent("copilot", true, null),
                TmpAgent("hermes-telegram", null, null),
                TmpAgent("hermes", null, null),
                TmpAgent("omp", null, null),
            ),
            "w2",
            emptyList(),
        )
        assertEquals(listOf("pi", "omp"), probe.approvedAgents().map { it.name })
        assertEquals(TmpAgent("pi", true, "m1"), probe.approvedAgents()[0])
    }

    @Test fun unknownFieldsAreIgnored() {
        val reply = """{"ok":true,"launcher":true,"extra":1,"agents":[{"name":"pi","model_flag":true,"default_model":"m","nope":1}],"tmp":[],"workspace":"w9","zzz":2}"""
        assertEquals(
            TmpProbe(true, listOf(TmpAgent("pi", true, "m")), "w9", emptyList()),
            parseTmpProbe(reply),
        )
    }

    @Test fun probeStoreIsServerScopedAndDiscardsStaleGenerations() {
        val store = TmpProbeStore()
        assertNull(store.forServer("srv-a"))
        val a1 = store.nextGeneration("srv-a")
        store.store("srv-a", a1, TmpProbeResult.Unsupported)
        assertEquals(TmpProbeResult.Unsupported, store.forServer("srv-a"))
        assertNull(store.forServer("srv-b"))

        // A newer request for the same server supersedes the older generation and clears the offered
        // result first: storing under the old generation (a late completion) is discarded outright.
        val a2 = store.nextGeneration("srv-a")
        assertNull(store.forServer("srv-a"))
        store.store("srv-a", a1, TmpProbeResult.Unknown)
        assertNull(store.forServer("srv-a"))
        store.store("srv-a", a2, TmpProbeResult.Unknown)
        assertEquals(TmpProbeResult.Unknown, store.forServer("srv-a"))

        // Switching servers clears the slot; a late completion for the old server cannot land in it.
        val b1 = store.nextGeneration("srv-b")
        assertNull(store.forServer("srv-a"))
        assertNull(store.forServer("srv-b"))
        store.store("srv-a", a2, TmpProbeResult.Unsupported)
        assertNull(store.forServer("srv-b"))
        val supported = TmpProbeResult.Supported(TmpProbe(true, emptyList(), "w2", emptyList()))
        store.store("srv-b", b1, supported)
        assertEquals(supported, store.forServer("srv-b"))
        assertNull(store.forServer("srv-a"))
    }

    @Test fun probeStoreGenerationIsMonotonicAcrossServerSwitchesABA() {
        val store = TmpProbeStore()
        val a1 = store.nextGeneration("srv-a")
        assertEquals(true, store.store("srv-a", a1, TmpProbeResult.Unsupported))

        // Switch to B and back to A: the second A request must not reuse a1, or the original A
        // completion (still in flight) would store over the new A's cleared slot.
        val b1 = store.nextGeneration("srv-b")
        val a2 = store.nextGeneration("srv-a")
        assertTrue("generations never repeat across switches", a2 > b1 && b1 > a1)
        assertNull(store.forServer("srv-a")) // every refresh clears the offered result first
        assertEquals(false, store.store("srv-a", a1, TmpProbeResult.Unknown)) // stale original completion
        assertNull(store.forServer("srv-a")) // ...and it mutated nothing observable in the store
        assertEquals(false, store.store("srv-a", b1, TmpProbeResult.Unknown))
        assertEquals(true, store.store("srv-a", a2, TmpProbeResult.Unknown))
        assertEquals(TmpProbeResult.Unknown, store.forServer("srv-a"))
        assertNull(store.forServer("srv-b"))
    }

    // ---- exit-aware result parsing (PLAN 4.1: exit 3 with the no-launcher refusal is unsupported) ----

    private val noLauncher = """{"ok":false,"phase":"probe","why":"no launcher"}"""

    @Test fun resultParserDistinguishesUnsupportedFromUnknown() {
        assertEquals(TmpProbeResult.Unsupported, parseTmpProbeResult(noLauncher, 3))
        // The same reply on any other exit, or an almost-refusal, is unknown, never unsupported.
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult(noLauncher, 0))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult(noLauncher, 5))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult("""{"ok":false,"phase":"probe","why":"boom"}""", 3))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult("""{"ok":false,"phase":"lock","why":"no launcher"}""", 3))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult("""{"ok":false,"phase":"probe","why":"no launcher"} trailing""", 3))
        // A success-shaped body on a nonzero exit is unknown, never supported.
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult(full, 3))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult(full, 5))
        // Malformed and oversized replies are unknown at any exit.
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult("not json", 0))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult("x".repeat(TMP_STATUS_OUTPUT_LIMIT + 1), 0))
        assertEquals(TmpProbeResult.Unknown, parseTmpProbeResult("x".repeat(TMP_STATUS_OUTPUT_LIMIT + 1), 3))
        // Exit 0 with a clean reply is supported, with the parsed probe carried through.
        val supported = parseTmpProbeResult(full, 0)
        assertEquals(parseTmpProbe(full), (supported as TmpProbeResult.Supported).probe)
    }

    // ---- transport (fake wire only; read-only, no live probe) -------------------------------------

    private class FakeWire(var reply: ExecResult) : Herdr.Commands {
        override var connection: Any? = Any()
        var command: String? = null
        var stdin: ByteArray? = null
        var pinned: Any? = null
        var markedAsWrite: Boolean? = null

        override suspend fun bulk(command: String): ExecResult = error("bulk not used by tmpProbe")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            error("immediate not used by tmpProbe")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            this.command = command
            stdin = input
            pinned = expectedConnection
            markedAsWrite = kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.WriteCommand] != null
            return reply
        }
    }

    private fun fakeHerdr(wire: FakeWire): Herdr {
        val ssh = HerdrSsh("[IP_ADDRESS]", 1, "fake", Credentials(null, null), null, { null })
        return Herdr(ssh, "/fixture/herdr", Backend.TUI, null, wire)
    }

    @Test fun tmpProbeSendsPinnedProbeCommandWithScriptOnStdin() = runBlocking {
        val wire = FakeWire(ExecResult(0, full, ""))
        val herdr = fakeHerdr(wire)
        val script = "print('tmp_pane probe')".toByteArray()
        val result = herdr.tmpProbe(wire.connection!!, script)
        assertEquals("HERDR_BIN_PATH='/fixture/herdr' \"\$([ -x /usr/bin/python3 ] && echo /usr/bin/python3 || echo python3)\" -I -B - probe", wire.command)
        assertTrue(script.contentEquals(wire.stdin!!))
        assertTrue(wire.pinned === wire.connection)
        assertEquals("a read-only probe is never marked as a write", false, wire.markedAsWrite)
        assertEquals(parseTmpProbe(full), (result as TmpProbeResult.Supported).probe)
    }

    @Test fun tmpProbeDistinguishesUnsupportedOnTheWire() = runBlocking {
        val conn = Any()
        // Exit 3 with the server's no-launcher refusal: unsupported (the feature stays hidden).
        assertEquals(
            TmpProbeResult.Unsupported,
            fakeHerdr(FakeWire(ExecResult(3, noLauncher, ""))).tmpProbe(conn, ByteArray(0)),
        )
        // Any other nonzero exit, an empty reply, or a malformed body: unknown, never claimed either way.
        assertEquals(TmpProbeResult.Unknown, fakeHerdr(FakeWire(ExecResult(5, "", "boom"))).tmpProbe(conn, ByteArray(0)))
        assertEquals(TmpProbeResult.Unknown, fakeHerdr(FakeWire(ExecResult(0, "not json", ""))).tmpProbe(conn, ByteArray(0)))
        assertEquals(TmpProbeResult.Unknown, fakeHerdr(FakeWire(ExecResult(3, full, ""))).tmpProbe(conn, ByteArray(0)))
    }
}
