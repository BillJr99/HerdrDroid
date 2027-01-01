package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 2.2.33: the app's plugin list is the repository's: every folder is in it, in the APK and in the README. */
@RunWith(RobolectricTestRunner::class)
class PluginList2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }

    @Test fun everyPluginFolderIsInTheList() {
        val folders = File(repo, "plugins").listFiles().orEmpty()
            .filter { File(it, "plugin.toml").isFile }.map { "plugins/${it.name}" }
        assertEquals(folders.sorted(), AppPlugin.entries.map { it.source }.sorted())
    }

    /** Remove leftovers promises these; one the rule refuses would never go. */
    @Test fun everyLeftoverOfAShippedPluginMayBeRemoved() {
        for (p in AppPlugin.entries) for (leaf in PluginSpecs.spec(p.key).leaves) assertTrue("${p.key} $leaf", leafAllowed(p, leaf))
        for (bad in listOf(".local/state/herdr/plugins", ".local/state/herdr/plugins/other", ".local/state/herdr/plugins/${AppPlugin.BOARD.id}/../x"))
            assertFalse(bad, leafAllowed(AppPlugin.BOARD, bad))
    }

    @Test fun eachHasTheIdOfItsManifestAndNamesEveryFileThatItRuns() {
        for (p in AppPlugin.entries) {
            val toml = File(repo, "${p.source}/plugin.toml").readText()
            assertTrue(p.key, Regex("""^id = "${Regex.escape(p.id)}"$""", RegexOption.MULTILINE).containsMatchIn(toml))
            // The manifest herdr reads carries the same version as the one the app reads.
            assertEquals(p.key, manifestVersion(File(repo, "${p.source}/${p.manifest}").readText()), manifestVersion(toml))
            assertNotNull(p.key, manifestVersion(toml))
            val code = File(repo, p.source).listFiles().orEmpty().filter { it.isFile }.map { it.name } - "plugin.toml"
            assertEquals(p.key, code.sorted(), p.files.sorted())
            // The switches are the manifest's, with the manifest's words and scope.
            assertEquals(p.key, PluginSpecs.spec(p.key).settings.map { it.key }, p.settings.map { it.key })
            for ((row, setting) in PluginSpecs.spec(p.key).settings.zip(p.settings)) {
                assertEquals(p.key, row.label, setting.label)
                assertEquals(p.key, row.text, setting.does)
                assertEquals(p.key, row.scope == "per-server", setting.perServer)
            }
        }
    }

    @Test fun theApkCarriesEachOneAsItIsInTheRepository() {
        val assets = RuntimeEnvironment.getApplication().assets
        for (p in AppPlugin.entries) for (name in p.files)
            assertTrue("${p.key}/$name", assets.open("${p.asset}/$name").use { it.readBytes() }.contentEquals(File(repo, "${p.source}/$name").readBytes()))
    }

    @Test fun theReadmeHasARowForEachAndLinksItsOwnReadme() {
        val readme = File(repo, "README.md").readText()
        val section = readme.substringAfter("\n## Plugins\n").substringBefore("\n## ")
        for (p in AppPlugin.entries) {
            assertTrue(p.key, "| **${p.label}** ([README](${p.source}/README.md)) |" in section)
            assertTrue("what ${p.key} can access", "- **${p.label}** " in section.substringAfter("### What a plugin can access"))
            assertTrue("how ${p.key} is removed by hand", p.id in section)
            val row = section.lines().first { it.startsWith("| **${p.label}** ([README]") }
            // 2.3.6: the settings are on the plugin's own page, not in this row.
            assertTrue("${p.key} names its own page", "Its own page" in row)
        }
        assertTrue("the notice is there word for word", com.billmongan.herdrdroid.herdr.ApprovalNotice.DEFAULT in section)
    }

    /** 2.3.5: "Settings › X" in the README is a page of Settings, and not one that moved to the left menu. */
    @Test fun everySettingsPathInTheReadmeExists() {
        val pages = com.billmongan.herdrdroid.ui.SettingsPart.entries.filter { it.inSettings }.map { it.title }
        val named = Regex("Settings(?:\\*\\*)? ?[›→] ?(?:\\*\\*)?([A-Z][A-Za-z ]+)").findAll(File(repo, "README.md").readText()).map { it.groupValues[1].trim() }.toList()
        assertTrue("the pattern still finds them", named.size > 5)
        assertEquals(emptyList<String>(), named.filter { it !in pages })
    }

    /** Paths in the code that are only read, or belong to another program. A path that the app or a plugin writes goes in the README. */
    private val onlyRead = setOf(
        ".claude/projects", ".claude/sessions/", ".codex/sessions", ".freehand",
        ".omp/agent", ".omp/agent/sessions", ".kiro/sessions/cli/", ".hermes/scripts/subscription_quota_entrypoint.py",
        ".local", ".local/bin", ".local/bin/", ".local/bin/ask-queue", ".local/bin/hc", ".local/bin/herdr", ".local/bin/hermes", "bin", "bin/", "bin/ask-queue",
        ".local/share/muse/session-index.db", ".local/share/muse/sessions/", ".local/state", ".local/state/herdr-core/default/default.sock",
        ".local/state/herdrdroid/context-use.json", ".local/share/herdrdroid/provider-usage.json", "agents", "agents/omp", "agents/tasks/pane-cooldown.json",
        ".meta.json", ".session.lock", "manifest.json", "meta.json", "session.json", "session.lock", "needs-user", "waiting-on-user",
    )
    /** herdr's own socket and pane setup, which are only read, and the key line that the app asks a person to add. */
    private val readLines = listOf("herdr.sock", "agent-startup.", "authorized_keys")

    @Test fun everyServerPathInTheCodeIsInTheReadmeOrOnlyRead() {
        val section = File(repo, "README.md").readText().substringAfter("\n## What HerdrDroid saves on your server\n").substringBefore("\n## ")
        val home = listOf(
            Regex("""(?:~/|HOME/|HOME\\?"/|home\(\)(?:\.resolve\(\))? ?/ ?["']|HOME / ["']|home\.resolve\(\) / ["'])(\.?[A-Za-z][\w./-]*)"""),
            Regex("""["'](\.[a-z][a-z-]*/[\w./-]+)["']"""),
        )
        val stateFile = Regex("""["'](\.?[a-z][a-z-]*(?:\.(?:json|log|lock|tsv)|-user)|\.board[a-z.-]*|\.rev-cache\.json)["']""")
        val code = File(repo, "app/src/main/java").walk().filter { it.extension == "kt" } + File(repo, "app/src/main/assets").walk().filter { it.extension == "py" } +
            AppPlugin.entries.asSequence().flatMap { p -> p.program.asSequence().filter { it.endsWith(".py") || it.startsWith("user-") }.map { File(repo, "${p.source}/$it") } }
        val missing = sortedMapOf<String, String>()
        for (file in code) for (line in file.readLines().map { it.trim() }) {
            if (listOf("//", "*", "/*", "#").any(line::startsWith) || readLines.any(line::contains)) continue
            for (pattern in if (file.extension != "kt") home + stateFile else home) for (hit in pattern.findAll(line)) {
                val path = hit.groupValues[1]
                if (path !in onlyRead && path.trimEnd('.', '/') !in section) missing[path] = file.name
            }
        }
        assertEquals("write these in the README's section, or add them to onlyRead", emptyMap<String, String>(), missing.toMap())
        for (p in AppPlugin.entries) assertTrue(p.key, "<a id=\"${p.savesLink.substringAfter('#')}\"></a>" in section)
    }

    @Test fun olderIsJudgedByNumber() {
        assertTrue(olderThan("1.9.0", "1.10.0"))
        assertTrue(olderThan("1.0", "1.0.1"))
        assertFalse("never a step back", olderThan("2.0.0", "1.9.9"))
        assertFalse(olderThan("1.0.0", "1.0.0")); assertFalse(olderThan("1.0", "1.0.0"))
        assertFalse(olderThan(null, "1.0.0")); assertFalse(olderThan("1.0.0", null))
        assertTrue(olderThan("dev", "1.0.0"))
    }

    @Test fun anAnswerThatIsNoListIsNotNotInstalled() {
        assertNull(parsePluginInfo(JSONObject("""{"error":{"message":"busy"}}"""), "herdrdroid.board"))
        assertEquals(false, parsePluginInfo(JSONObject("""{"result":{"plugins":[]}}"""), "herdrdroid.board")?.installed)
    }

    @Test fun theConfirmationNamesTheServerTheFilesAndTheCommands() {
        for (p in AppPlugin.entries) {
            val text = pluginConfirmation(p, PluginAct.INSTALL, PluginState.Absent(), "Desk", "dev", "1.0.0")
            for (part in p.switches.map { "This also turns on, for Desk: ${it.label}. ${it.does}" } + p.files + listOf("Desk", "as dev", p.folder, if (p.host == PluginHost.HERDR) "herdr plugin link ${p.folder}" else "hermes plugins enable"))
                assertTrue("$part in $text", part in text)
        }
        val own = pluginConfirmation(AppPlugin.APPROVALS, PluginAct.UPDATE, PluginState.Installed("0.9.0", true, own = "/work/mine", newer = "1.0.0"), "Desk", "dev", "1.0.0")
        assertTrue(own, "currently at /work/mine" in own)
        assertFalse("an update turns on nothing", "turns on" in own)
        val changed = PluginState.Installed("1.0.0", true, newer = "1.2.0", changed = true)
        val board = pluginConfirmation(AppPlugin.BOARD, PluginAct.UPDATE, changed, "Desk", "dev", "1.2.0")
        for (part in listOf("was changed on Desk", "keeps the changed files under $REPLACED_DIR", "still writes \"todo\" gets \"backlog\"")) assertTrue(board, part in board)
        assertFalse("no backup of a folder that is not written to", "keeps the changed files under" in pluginConfirmation(AppPlugin.BOARD, PluginAct.UPDATE, changed.copy(own = "/work/mine"), "Desk", "dev", "1.2.0"))
        assertTrue("Its settings stay as they are, and show again if you install it again." in pluginConfirmation(AppPlugin.APPROVALS, PluginAct.REMOVE, changed, "Desk", "dev", "1.0.0"))
        assertFalse("a remove turns nothing off", "turns off" in pluginConfirmation(AppPlugin.APPROVALS, PluginAct.REMOVE, changed, "Desk", "dev", "1.0.0"))
    }

    @Test fun everyVersionOfTheProgramFilesIsInTheListOfShippedOnes() {
        val shipped = File(repo, "plugins/shipped.sha256").readLines()
        val missing = AppPlugin.entries.flatMap { p -> p.files.map { "${sha256(File(repo, "${p.source}/$it").readBytes())} ${p.key}/$it" } } - shipped.toSet()
        assertEquals("add these lines to plugins/shipped.sha256", emptyList<String>(), missing)
        assertEquals(shipped.distinct(), shipped)
    }

    @Test fun aCopyIsTheAppsAnOldOneOrChanged() {
        val copy = PluginCopy("2.0.0", mapOf("a.py" to "a2", "m.toml" to "m2"), setOf("a1 a.py", "a2 a.py", "m1 m.toml", "m2 m.toml"))
        assertEquals(PluginFiles.SAME, compareFiles(copy.hashes, copy))
        assertEquals(PluginFiles.OLD, compareFiles(mapOf("a.py" to "a1", "m.toml" to "m2"), copy))
        assertEquals("a file is missing", PluginFiles.OLD, compareFiles(mapOf("a.py" to "a2"), copy))
        assertEquals(PluginFiles.CHANGED, compareFiles(mapOf("a.py" to "mine", "m.toml" to "m2"), copy))
        assertEquals("another file's hash is no version of this one", PluginFiles.CHANGED, compareFiles(mapOf("a.py" to "m1", "m.toml" to "m2"), copy))
        assertNull(compareFiles(emptyMap(), copy)); assertNull(compareFiles(copy.hashes, null))
    }

    @Test fun theHashesAreReadFromARealFolder() {
        val roots = mapOf(AppPlugin.BOARD to File(repo, "plugins/board").path, AppPlugin.COGLOAD to "/no/such/folder")
        val run = ProcessBuilder("sh", "-c", pluginHashCommand(roots)).start()
        val got = parseHashes(run.inputStream.bufferedReader().readText())
        assertEquals(mapOf(AppPlugin.BOARD to AppPlugin.BOARD.program.associateWith { sha256(File(repo, "plugins/board/$it").readBytes()) }), got)
    }

    private fun run(vararg command: String, input: String = ""): Pair<Int, String> {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        p.outputStream.use { it.write(input.toByteArray()) }
        return p.inputStream.bufferedReader().readText().let { p.waitFor() to it }
    }

    /** Over your own login a queue may take a yes without a code: only a file that this repository had is run there. */
    @Test fun aPluginFileThatSomebodyChangedIsNotRun() {
        val dir = java.nio.file.Files.createTempDirectory("plugin").toFile()
        try {
            val file = File(dir, "approvals.py").apply { writeText("import json, sys\nprint(json.dumps({'ok': True, 'args': sys.argv, 'file': __file__, 'in': sys.stdin.read()}))\n") }
            fun go(sums: List<String>) = run("python3", "-I", "-B", "-c", pluginLauncher(sums), file.path, "info", input = "{}")
            val (ok, said) = go(listOf("0".repeat(64), sha256(file.readBytes())))
            assertEquals(said, 0, ok)
            val o = JSONObject(said)
            assertEquals(listOf(file.path, "info", file.path, "{}"), listOf(o.getJSONArray("args").getString(0), o.getJSONArray("args").getString(1), o.getString("file"), o.getString("in")))
            val was = sha256(file.readBytes())
            file.writeText("print('ran')")
            for (sums in listOf(listOf(was), emptyList())) {
                val (exit, answer) = go(sums)
                assertEquals(2, exit)
                assertEquals(PLUGIN_CHANGED, JSONObject(answer).getJSONObject("error").getString("message"))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun everyPluginThatTheAppCallsRunsThroughTheCheck() {
        for (p in AppPlugin.entries) p.answersInfo?.let { script ->
            val text = File(repo, "${p.source}/$script").readBytes()
            val digest = sha256(text)
            assertTrue(script, ShippedPlugins.has(p, script, digest))
            assertTrue(script, digest in ShippedPlugins.of(script))
            val (_, said) = run("python3", "-I", "-B", "-c", pluginLauncher(ShippedPlugins.of(script)), File(repo, "${p.source}/$script").path, "no-such-command", input = "{}")
            assertFalse("$script: $said", PLUGIN_CHANGED in said || "Traceback" in said)
        }
    }

    @Test fun aFileThatArrivesCutFailsAndTheNextUploadReplacesIt() {
        val dir = java.nio.file.Files.createTempDirectory("upload").toFile()
        try {
            val file = File(dir, ".a.tmp")
            assertEquals(0, run("sh", "-c", uploadCommand(file.path, sha256("whole".toByteArray())), input = "whole").first)
            assertEquals("whole", file.readText())
            val (exit, said) = run("sh", "-c", uploadCommand(file.path, sha256("whole".toByteArray())), input = "who")
            assertTrue(said, exit == 1 && "did not arrive whole" in said)
            assertEquals(0, run("sh", "-c", uploadCommand(file.path, sha256("whole".toByteArray())), input = "whole").first)
            assertEquals("whole", file.readText())
        } finally { dir.deleteRecursively() }
    }
}
