package com.billmongan.herdrdroid.ui

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardSnapshot
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.loop
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.Vaults
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.Key
import java.security.KeyStoreSpi
import java.security.MessageDigest
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.spec.SecretKeySpec

/** 2.3.7: the Loop plugin's page, against the shipped plugins/loop/loop.py run by python3 in a temp folder. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1600dp")
class LoopSettings237UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }

    /** What the real loop program got on stdin, by command. */
    private val requests = mutableListOf<Pair<String, JSONObject>>()
    private lateinit var dir: File
    private lateinit var home: File
    private lateinit var state: File

    class FakeKeys : KeyStoreSpi() {
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineContainsAlias(alias: String) = alias in keys
        override fun engineDeleteEntry(alias: String) { keys.remove(alias) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(alias: String) = alias in keys
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String, key: ByteArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String, cert: Certificate?) = Unit
    }

    private class FakeProvider : Provider("AndroidKeyStore", 1.0, "made up") {
        init { putService(object : Service(this, "KeyStore", "AndroidKeyStore", FakeKeys::class.java.name, null, null) {
            override fun newInstance(constructorParameter: Any?): Any = FakeKeys()
        }) }
    }

    @Before fun store() {
        Security.addProvider(FakeProvider())
        keys.clear()
        keys[Vaults.PW_NEW] = SecretKeySpec(ByteArray(16) { 1.toByte() }, "AES")
        keys[Vaults.CH_NEW] = SecretKeySpec(ByteArray(16) { 2.toByte() }, "AES")
        Vaults.thereForTest = true
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.getSharedPreferences("loop", Context.MODE_PRIVATE).edit().clear().commit()
        dir = Files.createTempDirectory("loop-page").toFile()
        home = File(dir, "home").apply { mkdirs() }
        state = File(home, ".local/state/herdr/plugins/${AppPlugin.LOOP.id}").apply { mkdirs() }
        requests.clear()
    }

    @After fun close() {
        Security.removeProvider("AndroidKeyStore")
        Vaults.thereForTest = null
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
        dir.deleteRecursively()
    }

    /** The shipped program, run as the server would run it, in the temp folder. Returns its exit code and output. */
    private fun startRealProgram(fakeHerdr: File, command: String, input: ByteArray, folder: File = state): Pair<Int, String> {
        val pb = ProcessBuilder("bash", "-c", command.replace("/fixture/herdr", fakeHerdr.absolutePath))
        pb.environment().apply {
            put("HOME", home.absolutePath)
            put("HERDR_BIN_PATH", fakeHerdr.absolutePath)
            put("HERDR_PLUGIN_STATE_DIR", folder.absolutePath)
            put("PATH", dir.absolutePath + ":" + getOrDefault("PATH", "/usr/bin:/bin"))
            put("LANG", "C.UTF-8")
        }
        pb.redirectErrorStream(true)
        val p = pb.start()
        p.outputStream.use { it.write(input) }
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        if (code != 0) println("loop program exit $code: $out")
        return code to out
    }

    private fun runShell(command: String, input: ByteArray): Int {
        val pb = ProcessBuilder("bash", "-c", command)
        pb.environment().put("HOME", home.absolutePath)
        pb.redirectErrorStream(true)
        val p = pb.start()
        p.outputStream.use { it.write(input) }
        val code = p.waitFor()
        if (code != 0) println("shell exit $code: ${p.inputStream.bufferedReader().readText()}")
        return code
    }

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        rig.state("panes", listOf(rig.a.pane().copy(terminalId = "t1", sessionId = "s1")))
        rig.a.plugins.listWorks = true
        rig.a.plugins.links += AppPlugin.LOOP.links.map { it.name }
        val root = File(dir, "root").apply { mkdirs() }
        File(repo, "plugins/loop/loop.py").copyTo(File(root, "loop.py"), overwrite = true)
        File(repo, "plugins/loop/private_panes.py").copyTo(File(root, "private_panes.py"), overwrite = true)
        val fakeHerdr = File(dir, "herdr")
        fakeHerdr.writeText(
            """#!/bin/sh
if [ "${'$'}1" = "api" ]; then
cat <<'JSON'
{"result":{"snapshot":{"tabs":[{"tab_id":"tab","label":"claude"}],"panes":[{"pane_id":"p1","label":"claude"}],"agents":[{"pane_id":"p1","tab_id":"tab","agent":"claude","agent_status":"idle","terminal_id":"t1","agent_session":{"value":"s1"}}]}}}
JSON
elif [ "${'$'}1" = "pane" ]; then
cat <<'TEXT'
● Reading the sample file.

────────
❯
────────
  claude-3.7 · 3 background tasks
TEXT
fi
""".trimIndent(),
        )
        fakeHerdr.setExecutable(true)
        rig.a.plugins.herdr[AppPlugin.LOOP.id] = FakePlugins.Entry("1.1.0", true, root.absolutePath)
        rig.a.plugins.real = { command, input ->
            when {
                command.contains("loop.py") -> {
                    if (command.endsWith(" start")) {
                        val current = com.billmongan.herdrdroid.plugins.sha256(File(repo, "plugins/loop/loop.py").readBytes())
                        assertTrue(current in command)
                        // Loop and Questions ship the same script. Count each version once.
                        val old = com.billmongan.herdrdroid.plugins.ShippedPlugins.of("loop.py").toSet() - current
                        assertTrue("no launcher fallback to a previous start protocol", old.none { it in command })
                    }
                    val body = runCatching { JSONObject(String(input)) }.getOrNull()
                    if (body?.has("token") == true) assertFalse("token in command", command.contains(body.getString("token")))
                    if (body != null) requests += command.substringAfterLast(' ') to body
                    val (code, out) = startRealProgram(fakeHerdr, command, input)
                    com.billmongan.herdrdroid.ssh.ExecResult(code, out, "")
                }
                command.startsWith("install -d -m 700 ") ->
                    com.billmongan.herdrdroid.ssh.ExecResult(runShell(command, input), "", "")
                else -> null
            }
        }
        // Hold only the fixture worker lock. No real worker can type during these page tests.
        val worker = ProcessBuilder("python3", "-I", "-c",
            "import fcntl, sys; f=open(sys.argv[1], 'w'); fcntl.flock(f, fcntl.LOCK_EX); print('ready', flush=True); sys.stdin.read()",
            File(state, "lock").path).start()
        try {
            check(worker.inputStream.bufferedReader().readLine() == "ready")
            rig.test()
        } finally {
            worker.outputStream.close()
            worker.waitFor()
            rule.runOnUiThread { rig.close() }
        }
    }

    private fun AskRig.settled(id: String = a.server.id) {
        rule.waitUntil(10_000) {
            rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } }
        }
    }

    private fun AskRig.rowFile(pane: String = "p1") = File(state, "loops/$pane.json")

    private fun AskRig.writeRow() {
        val now = System.currentTimeMillis() / 1000
        rowFile().parentFile!!.mkdirs()
        rowFile().writeText(JSONObject()
            .put("id", "row-1").put("pane", "p1").put("agent", "claude").put("interval", 5).put("rounds", 3)
            .put("rounds_done", 1).put("next_round", now + 300).put("last", JSONObject().put("reason", "sent"))
            .toString())
    }

    @Test fun thePageListsALoopAndStopsIt() = rig {
        writeRow()
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        assertTrue("the real list answered", rule.runOnIdle { vm.loop.loops(a.server.id).any { it.id == "row-1" } })
        rule.waitForIdle()
        rule.onNodeWithTag("loop-row-${a.server.id}-p1").assertExists()
        rule.onNodeWithText("1 of 3 rounds").assertExists()
        rule.onNodeWithTag("loop-stop-${a.server.id}-p1").performClick()
        rule.waitUntil(10_000) { !rowFile().exists() }
        val stop = requests.lastOrNull { it.first == "stop" }?.second
        assertEquals("the stop named the loop", "row-1", stop?.optString("id"))
        assertEquals("p1", stop?.optString("pane"))
    }

    @Test fun startingALoopSendsThePromptAndTheVerifier() = rig {
        val other = File(dir, "unrelated").apply { writeText("untouched") }
        Files.createSymbolicLink(File(state, ".token.tmp").toPath(), other.toPath())
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val loopState = rule.runOnIdle { vm.pluginChecks.state(a.server.id, AppPlugin.LOOP) }
        assertTrue("LOOP state: $loopState", loopState is PluginState.Installed)
        rule.waitForIdle()
        rule.onNodeWithTag("loop-pane-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-pane-${a.server.id}-p1").performClick()
        rule.onNodeWithTag("loop-prompt-${a.server.id}").performTextInput("Status?")
        rule.onNodeWithTag("loop-rounds-${a.server.id}").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-start-go-${a.server.id}").performClick()
        rule.waitUntil(10_000) { rowFile().exists() }
        val start = requests.firstOrNull { it.first == "start" }?.second
        assertNotNull("the real program got the start", start)
        val token = start!!.optString("token")
        assertTrue("64 lowercase hex characters", Regex("[0-9a-f]{64}").matches(token))
        assertEquals("Status?", start.optString("prompt"))
        assertEquals("p1", start.optString("pane"))
        assertEquals(3, start.optInt("rounds"))
        assertEquals(listOf("claude", "t1", "s1"), List(3) { start.getJSONArray("occupant").getString(it) })
        assertEquals("untouched", other.readText())
        val verifier = File(state, "token").readText()
        assertEquals("the file holds only the SHA-256 of the token",
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.US_ASCII))
                .joinToString("") { "%02x".format(it) }, verifier)
        val perms = Files.getPosixFilePermissions(File(state, "token").toPath())
        assertEquals("owner only", setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE), perms)
    }

    @Test fun resumeBoardWorkSendsAGoalAndNoPrompt() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val id = a.server.id
        rule.onNodeWithTag("loop-pane-$id").performClick()
        rule.onNodeWithTag("loop-pane-$id-p1").performClick()
        rule.onNodeWithTag("loop-goal-$id").performClick()
        rule.onNodeWithTag("loop-prompt-$id").assertDoesNotExist()
        rule.onNodeWithTag("loop-rounds-$id").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-$id").performClick()
        rule.onNodeWithTag("loop-start-go-$id").performClick()
        rule.waitUntil(10_000) { rowFile().exists() }
        val start = requests.firstOrNull { it.first == "start" }?.second
        assertNotNull("the real program got the start", start)
        assertEquals("board", start!!.optString("goal"))
        assertEquals("worker", start!!.optString("owner"))
        assertFalse("a goal loop sends no prompt", start.has("prompt"))
        assertEquals("p1", start.optString("pane"))
        val row = JSONObject(rowFile().readText())
        assertEquals("board", row.optString("goal"))
        assertTrue("the pane label is the card owner", row.optString("owner").isNotBlank())
        assertTrue("no prompt is stored", row.isNull("prompt"))
    }

    @Test fun resumeBoardWorkCanPickADoingCard() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val id = a.server.id
        val card = BoardCard(JSONObject().put("id", "lane-1").put("title", "Loop goal card")
            .put("status", "doing").put("owner", "worker").put("next", "Write the next piece"))
        rule.runOnIdle {
            vm!!.boardStore.connected(id, "store")
            vm!!.boardStore.snapshot(id, BoardSnapshot(null, listOf(card)))
        }
        rule.onNodeWithTag("loop-pane-$id").performClick()
        rule.onNodeWithTag("loop-pane-$id-p1").performClick()
        rule.onNodeWithTag("loop-goal-$id").performClick()
        rule.onNodeWithTag("loop-card-$id").performClick()
        rule.onNodeWithTag("loop-card-$id-lane-1").performClick()
        rule.onNodeWithTag("loop-rounds-$id").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-$id").performClick()
        rule.onNodeWithTag("loop-summary-$id").assertTextContains("lane-1", substring = true)
        rule.onNodeWithTag("loop-start-go-$id").performClick()
        rule.waitUntil(10_000) { rowFile().exists() }
        val start = requests.firstOrNull { it.first == "start" }?.second
        assertNotNull("the real program got the start", start)
        assertEquals("lane-1", start!!.optString("goal"))
        assertEquals("worker", start!!.optString("owner"))
        assertFalse("a goal loop sends no prompt", start.has("prompt"))
    }

    @Test fun stoppingP1OnTheOtherServerLeavesThisP1Running() = rig {
        writeRow()
        val other = File(dir, "other")
        val row = File(other, "loops/p1.json")
        row.parentFile!!.mkdirs()
        row.writeText(rowFile().readText().replace("row-1", "row-2"))
        b.plugins.listWorks = true
        b.plugins.herdr[AppPlugin.LOOP.id] = FakePlugins.Entry("1.1.0", true, File(dir, "root").absolutePath)
        b.plugins.links += AppPlugin.LOOP.links.map { it.name }
        var stopId: String? = null
        b.plugins.real = { command, input ->
            if (command.endsWith(" stop")) stopId = JSONObject(String(input)).getString("id")
            if ("loop.py" !in command) null else {
                val (code, out) = startRealProgram(File(dir, "herdr"), command, input, other)
                com.billmongan.herdrdroid.ssh.ExecResult(code, out, "")
            }
        }
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        settled(b.server.id)
        rule.onNodeWithTag("loop-worker-${a.server.id}").assertTextContains("Worker running")
        rule.onNodeWithTag("loop-worker-${b.server.id}").assertTextContains("Worker stopped", substring = true)
        rule.onNodeWithTag("loop-stop-${a.server.id}-p1").assertExists()
        rule.onNodeWithTag("loop-stop-${b.server.id}-p1").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals("row-2", stopId)
        rule.waitUntil(10_000) { !row.exists() }
        assertTrue(rowFile().exists())
        assertFalse(requests.any { it.first == "stop" })
    }

    @Test fun stopAllNamesOnlyTheLoopsOnThisServerAtDoubleFont() = rig {
        writeRow()
        rule.showPluginPages(this, font = 2f, plugin = AppPlugin.LOOP)
        settled()
        rule.onNodeWithText("Loops on ${a.server.label}").assertExists()
        rule.onNodeWithTag("loop-stop-all-${a.server.id}").performClick()
        rule.waitUntil(10_000) { !rowFile().exists() }
        assertEquals("row-1", requests.last { it.first == "stop-all" }.second.getJSONObject("ids").getString("p1"))
    }

    @Test fun badNumbersAndAChangedSessionInvalidateConfirmation() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val id = a.server.id
        rule.onNodeWithTag("loop-pane-$id").performClick()
        rule.onNodeWithTag("loop-pane-$id-p1").performClick()
        rule.onNodeWithTag("loop-prompt-$id").performTextInput("Status?")
        val rounds = rule.onNodeWithTag("loop-rounds-$id")
        rounds.performTextInput("-3")
        rule.onNodeWithTag("loop-summary-go-$id").assertIsNotEnabled()
        rounds.performTextClearance()
        rounds.performTextInput("3")
        rule.onNodeWithTag("loop-phrase-$id").performTextInput("FINISHED")
        rule.onNodeWithTag("loop-summary-go-$id").performClick()
        rule.onNodeWithTag("loop-summary-$id").assertTextContains("FINISHED", substring = true)
        rule.runOnIdle { state("panes", listOf(a.pane().copy(terminalId = "t1", sessionId = "new"))) }
        rule.onNodeWithTag("loop-start-go-$id").assertDoesNotExist()
        assertFalse(rowFile().exists())
    }

    @Test fun aFailedListDoesNotKeepAnActiveRow() = rig {
        writeRow()
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        rule.onNodeWithTag("loop-stop-${a.server.id}-p1").assertExists()
        a.plugins.listWorks = false
        rule.runOnIdle { vm.loop.refresh(a.server.id, true) }
        rule.waitForIdle()
        rule.onNodeWithTag("loop-stop-${a.server.id}-p1").assertDoesNotExist()
    }

    @Test fun leavingTheServerDuringProvisioningCancelsStart() = rig {
        val real = a.plugins.real!!
        a.plugins.real = { command, bytes ->
            real(command, bytes).also { if (command.startsWith("install -d")) state("current", b.server) }
        }
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val id = a.server.id
        rule.onNodeWithTag("loop-pane-$id").performClick()
        rule.onNodeWithTag("loop-pane-$id-p1").performClick()
        rule.onNodeWithTag("loop-prompt-$id").performTextInput("Status?")
        rule.onNodeWithTag("loop-rounds-$id").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-$id").performClick()
        rule.onNodeWithTag("loop-start-go-$id").performClick()
        rule.waitForIdle()
        assertFalse(requests.any { it.first == "start" })
    }

    @Test fun lockDuringVerifierRecoveryPreventsASecondStart() = rig {
        val real = a.plugins.real!!
        var writes = 0
        a.plugins.real = { command, bytes ->
            real(command, bytes).also {
                if (command.startsWith("install -d")) {
                    writes++
                    if (writes == 1) File(state, "token").delete() else state("locked", true)
                }
            }
        }
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val id = a.server.id
        rule.onNodeWithTag("loop-pane-$id").performClick()
        rule.onNodeWithTag("loop-pane-$id-p1").performClick()
        rule.onNodeWithTag("loop-prompt-$id").performTextInput("Status?")
        rule.onNodeWithTag("loop-rounds-$id").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-$id").performClick()
        rule.onNodeWithTag("loop-start-go-$id").performClick()
        rule.waitForIdle()
        assertEquals(2, writes)
        assertEquals(1, requests.count { it.first == "start" })
        assertFalse(rowFile().exists())
    }

    @Test fun aRefusalShowsThePluginsOwnWords() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val loopState = rule.runOnIdle { vm.pluginChecks.state(a.server.id, AppPlugin.LOOP) }
        assertTrue("LOOP state: $loopState", loopState is PluginState.Installed)
        rule.waitForIdle()
        rule.onNodeWithTag("loop-pane-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-pane-${a.server.id}-p1").performClick()
        rule.onNodeWithTag("loop-prompt-${a.server.id}").performTextInput("!rm -rf")
        rule.onNodeWithTag("loop-rounds-${a.server.id}").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-start-go-${a.server.id}").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.loop.problem(a.server.id) != null } }
        rule.onNodeWithTag("loop-error-${a.server.id}").assertExists()
        assertEquals("A command, a shell prompt and a memory prompt are not loop prompts.", vm.loop.problem(a.server.id))
    }

    companion object {
        val keys = mutableMapOf<String, Key>()
    }
}
