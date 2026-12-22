package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 2.2.13: the Board page's setup states, the probe, and the adopt and initialize modes. */
class BoardSetup2213Test {
    private val setupRoot = "/home/user/" + BOARD_SETUP_FOLDER.removePrefix("~/")

    private fun probe(plugin: String, store: String, vararg extra: Pair<String, Any>) =
        JSONObject().put("ok", true).put("plugin", plugin).put("store", store).apply { extra.forEach { put(it.first, it.second) } }

    @Test fun everyServerShapeMapsToItsRowAndAction() {
        fun kind(reply: JSONObject, ownRetry: Boolean = false) = boardSetupKind(parseBoardProbe(reply), ownRetry)
        assertEquals(BoardSetupKind.NO_PLUGIN, kind(probe("none", "none", "retry" to false)))
        assertEquals(BoardSetupKind.NO_PLUGIN, kind(probe("none", "empty")))
        assertEquals(BoardSetupKind.EXISTING_STORE, kind(probe("none", "valid", "cards" to 348)))
        assertEquals(BoardSetupKind.UNVERIFIED, kind(probe("none", "invalid")))
        assertEquals(BoardSetupKind.PLUGIN_NO_BOARD, kind(probe("disabled", "none", "setup_folder" to false)))
        val disabled = kind(probe("disabled", "valid"))
        assertEquals(BoardSetupKind.DISABLED_WITH_BOARD, disabled)
        assertEquals(BoardSetupMode.INITIALIZE, disabled.mode)
        assertTrue(boardSetupConfirmation(disabled, "Lab", "editor").contains("existing board"))
        assertEquals(BoardSetupKind.PLUGIN_NO_BOARD, kind(probe("enabled", "none")))
        assertEquals(BoardSetupKind.RETRY, kind(probe("disabled", "none", "retry" to true, "setup_folder" to true)))
        assertEquals(BoardSetupKind.RETRY, kind(probe("disabled", "none"), ownRetry = true))
        assertEquals(BoardSetupKind.RETRY, kind(probe("none", "valid", "retry" to true)))
        assertEquals(348, parseBoardProbe(probe("none", "valid", "cards" to 348)).cards)

        assertEquals("Install plugin and create board", BoardSetupKind.NO_PLUGIN.action)
        assertEquals("Create board", BoardSetupKind.PLUGIN_NO_BOARD.action)
        assertEquals("Use existing board", BoardSetupKind.EXISTING_STORE.action)
        assertEquals(BoardSetupMode.ADOPT, BoardSetupKind.EXISTING_STORE.mode)
        assertEquals(BoardSetupMode.INITIALIZE, BoardSetupKind.PLUGIN_NO_BOARD.mode)
        for (passive in listOf(BoardSetupKind.UNVERIFIED, BoardSetupKind.CORE, BoardSetupKind.OFFLINE, BoardSetupKind.CHECKING)) {
            assertNull(passive.action)
            assertNull(passive.mode)
        }
    }

    @Test fun malformedProbesAreRejected() {
        for (reply in listOf(
            JSONObject().put("ok", false).put("reason", "x"),
            probe("maybe", "none"),
            probe("none", "somewhere"),
            probe("none", "valid", "cards" to -1),
            JSONObject().put("ok", true).put("plugin", "none"),
        )) assertTrue(reply.toString(), runCatching { parseBoardProbe(reply) }.isFailure)
    }

    @Test fun adoptionConfirmationPromisesTheStoreIsKept() {
        val text = boardSetupConfirmation(BoardSetupKind.EXISTING_STORE, "Sample", "editor")
        assertTrue(text, text.contains("nothing is overwritten or reinitialized"))
        assertTrue(text.contains(BOARD_SETUP_FOLDER))
        assertTrue(boardSetupConfirmation(BoardSetupKind.PLUGIN_NO_BOARD, "Sample", "editor").contains("already installed"))
        assertTrue(boardSetupConfirmation(BoardSetupKind.NO_PLUGIN, "Sample", "editor").contains("creates a new board"))
    }

    @Test fun probeAndModesReachTheInstallerOnThePinnedConnection() = runBlocking {
        val commands = mutableListOf<String>()
        val fixture = object : Herdr.Commands {
            override val connection = Any()
            override suspend fun bulk(command: String): ExecResult = error("Expected pinned channels.")
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
                error("Not used")
            override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                assertSame(connection, expectedConnection)
                commands += command
                return ExecResult(0, probe("none", "valid", "cards" to 2).toString(), "")
            }
        }
        val client = Herdr(HerdrSsh("127.0.0.1", 1, "user", Credentials(null, null), null, { null }), "/fixture/herdr",
            Backend.TUI, null, fixture)
        assertEquals(BoardSetupKind.EXISTING_STORE, boardSetupKind(parseBoardProbe(client.probeBoardSetup(fixture.connection, "code"))))
        client.installBoardPlugin(fixture.connection, "code", ByteArray(0))
        client.installBoardPlugin(fixture.connection, "code", ByteArray(0), BoardSetupMode.ADOPT)
        client.installBoardPlugin(fixture.connection, "code", ByteArray(0), BoardSetupMode.INITIALIZE)
        assertEquals(4, commands.size)
        assertTrue(commands[0], commands[0].endsWith(" -I -B -c 'code' probe"))
        assertTrue(commands[1], commands[1].endsWith(" -I -B -c 'code'"))
        assertTrue(commands[2], commands[2].endsWith(" -I -B -c 'code' adopt"))
        assertTrue(commands[3], commands[3].endsWith(" -I -B -c 'code' initialize"))
        assertTrue(commands.all { it.startsWith("HERDR_BIN_PATH=") })
    }

    @Test fun adoptionInstallsOnlyWithoutARegistrationAndReportsTheKeptCards() = runBlocking {
        var inventories = 0
        val adopted = BoardSetup(
            current = { true },
            inventory = { if (inventories++ == 0) BoardInventory(false, null) else BoardInventory(true, setupRoot) },
            install = { JSONObject().put("ok", true).put("root", setupRoot).put("mode", "adopt").put("cards", 348) },
            verify = { assertEquals(setupRoot, it) },
            pause = {}, mode = BoardSetupMode.ADOPT,
        ).run {}
        assertTrue(adopted.message, adopted.message.contains("Verified the existing board (348 cards)"))

        val registered = BoardSetup({ true }, { BoardInventory(true, setupRoot) }, { error("Must not install") },
            { error("Must not verify") }, mode = BoardSetupMode.ADOPT).run {}
        assertTrue(registered.message.contains("already registered"))
    }

    @Test fun initializeUsesTheRegisteredFolderWhereverItIs() = runBlocking {
        val manual = "/home/user/herdr-plugins/board"
        var inventories = 0
        val initialized = BoardSetup(
            current = { true },
            inventory = { if (inventories++ == 0) BoardInventory(true, null) else BoardInventory(true, manual) },
            install = { JSONObject().put("ok", true).put("root", manual).put("mode", "initialize") },
            verify = { assertEquals(manual, it) },
            pause = {}, mode = BoardSetupMode.INITIALIZE,
        ).run {}
        assertTrue(initialized.message, initialized.message.contains("Verified the board."))

        val gone = BoardSetup({ true }, { BoardInventory(false, null) }, { error("Must not install") },
            { error("Must not verify") }, mode = BoardSetupMode.INITIALIZE).run {}
        assertTrue(gone.message.contains("no longer registered"))

        // A fresh install still has to land in the app's own setup folder.
        val elsewhere = BoardSetup({ true }, { BoardInventory(false, null) },
            { JSONObject().put("ok", true).put("root", manual) }, { error("Must not verify") }).run {}
        assertTrue(elsewhere.message.contains("did not complete"))
    }
}
