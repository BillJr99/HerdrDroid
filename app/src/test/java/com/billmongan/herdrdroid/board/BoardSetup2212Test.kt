package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BoardSetup2212Test {
    companion object {
        init {
            // Plain JUnit here: no HerdrApp sets the manifest reader, so read the repo's own files.
            val repo = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
                .first { java.io.File(it, "settings.gradle.kts").isFile }
            com.billmongan.herdrdroid.plugins.PluginSpecs.read =
                { key -> java.io.File(repo, "plugins/$key/plugin.toml").takeIf { it.isFile }?.readText() }
        }
    }

    private val installedRoot = "/home/user/" + BOARD_SETUP_FOLDER.removePrefix("~/")
    private val missing = BoardInventory(false, null)
    private val installed = BoardInventory(true, installedRoot)

    private fun inventory(vararg rows: JSONObject): JSONObject =
        JSONObject().put("result", JSONObject().put("plugins", JSONArray(rows.toList())))

    private fun row(id: String, enabled: Boolean) =
        JSONObject().put("plugin_id", id).put("enabled", enabled).put("plugin_root", installedRoot)

    @Test fun absenceRequiresACompleteInventoryWithoutEvenADisabledBoard() {
        assertEquals(missing, parseBoardInventory(inventory(row("sample.other", true))))
        assertEquals(BoardInventory(true, null), parseBoardInventory(inventory(row(BOARD_PLUGIN_ID, false))))
        assertEquals(installed, parseBoardInventory(inventory(row(BOARD_PLUGIN_ID, true))))
        assertTrue(runCatching { parseBoardInventory(JSONObject()) }.isFailure)
        assertTrue(runCatching {
            parseBoardInventory(inventory(row("sample.other", true).put("enabled", "true")))
        }.isFailure)
    }

    @Test fun fakeSshRunsConfirmedAssetOnThePinnedConnectionAndWaitsForBoardInfo() = runBlocking {
        val commands = mutableListOf<String>()
        val progress = mutableListOf<String>()
        val fixture = object : Herdr.Commands {
            override val connection = Any()
            override suspend fun bulk(command: String): ExecResult = error("Expected pinned channels.")
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
                assertSame(connection, expectedConnection)
                commands += command
                return ExecResult(0, (if (commands.size == 1) inventory() else inventory(row(BOARD_PLUGIN_ID, true))).toString(), "")
            }

            override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                assertSame(connection, expectedConnection)
                commands += command
                if (commands.size == 2) {
                    assertTrue(command.endsWith(" -I -B -c 'fixture code'"))
                    assertFalse(command.contains("fixture file bytes"))
                    val uploaded = JSONObject(input.toString(Charsets.UTF_8))
                    assertEquals(boardSetupFiles.toSet(), uploaded.keys().asSequence().toSet())
                    val file = uploaded.getJSONObject("board.py")
                    assertEquals("fixture file bytes", Base64.getDecoder().decode(file.getString("bytes")).toString(Charsets.UTF_8))
                    assertTrue(file.getString("sha256").matches(Regex("[0-9a-f]{64}")))
                    return ExecResult(0, JSONObject().put("ok", true).put("root", installedRoot).toString(), "")
                }
                assertTrue(command.endsWith(" '/home/user/.local/share/herdrdroid/plugins/board/board.py' info"))
                assertTrue("only a file that the app shipped runs", "hashlib.sha256(text)" in command)
                if (commands.size == 4) return ExecResult(1, "{}", "")
                return ExecResult(0, JSONObject().put("ok", true).put("interface_version", 1)
                    .put("store_id", "new-store").toString(), "")
            }
        }
        val ssh = HerdrSsh("127.0.0.1", 1, "user", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, fixture)
        val result = BoardSetup(
            current = { true },
            inventory = { client.boardInventory(fixture.connection) },
            install = { client.installBoardPlugin(fixture.connection, "fixture code", boardSetupBundle { "fixture file bytes".toByteArray() }) },
            verify = { client.boardEndpoint(it, fixture.connection).info() },
            pause = {},
        ).run { progress += it.message }
        assertEquals(6, commands.size)
        assertTrue(result.message, result.message.contains("Verified the board"))
        assertTrue(result.message.contains("Copied and verified bundled plugin files"))
        assertTrue(result.message.contains("Linked and enabled the plugin"))
        assertTrue(result.message.contains("Requested board initialization"))
        assertTrue(progress.last().contains("Verifying the initialized board"))
    }

    @Test fun noUploadFollowsADisabledPluginOrAChangedConnection() = runBlocking {
        val alreadyInstalled = BoardSetup({ true }, { BoardInventory(true, null) },
            { error("Must not upload") }, { error("Must not verify") }).run {}
        assertTrue(alreadyInstalled.message.contains("already registered"))

        var current = true
        val moved = BoardSetup({ current }, { current = false; missing },
            { error("Must not upload") }, { error("Must not verify") }).run {}
        assertTrue(moved.message.contains("connection changed"))
    }

    @Test fun onlyAnAuthorizedRetryReachesTheInstallerWithADisabledRegistration() = runBlocking {
        var writes = 0
        val disabled = BoardInventory(true, null)
        val refused = JSONObject().put("ok", false).put("step", "initializing")
            .put("reason", "Initialization did not finish.").put("retry_disabled", true)
        val setup = BoardSetup(
            current = { true },
            inventory = { disabled },
            install = { writes++; refused },
            verify = { error("Must not verify") },
            allowDisabledRetry = true,
        )
        val report = setup.run {}
        assertEquals(1, writes)
        assertTrue(report.retryDisabled)
    }

    @Test fun failureReportsTheStoppedStepAndDoesNotTouchAnotherRoot() = runBlocking {
        val refused = BoardSetup({ true }, { missing },
            { JSONObject().put("ok", false).put("step", "linking").put("reason", "The board already exists.") },
            { error("Must not verify") }).run {}
        assertTrue(refused.message.contains("Copied and verified"))
        assertTrue(refused.message.contains("Link stopped: The board already exists."))
        assertFalse(refused.message.contains("Linked and enabled"))

        var polls = 0
        var verified = false
        val mismatch = BoardSetup({ true },
            { if (polls++ == 0) missing else installed.copy(root = "/work/other-plugin") },
            { JSONObject().put("ok", true).put("root", installedRoot) },
            { verified = true }, pause = {}).run {}
        assertFalse(verified)
        assertEquals(13, polls)
        assertTrue(mismatch.message.contains("did not become ready"))
    }
}
