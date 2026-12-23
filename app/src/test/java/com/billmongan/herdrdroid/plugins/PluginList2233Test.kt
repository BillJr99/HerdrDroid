package com.billmongan.herdrdroid.plugins

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 2.2.33: the app's plugin list is the repository's: every folder is in it, in the APK and in the README. */
@RunWith(RobolectricTestRunner::class)
class PluginList2233Test {
    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
    private fun manifest(p: AppPlugin) = File(repo, "${p.source}/${p.manifest}").readText()

    @Test fun everyPluginFolderIsInTheList() {
        val folders = listOf("herdr-plugin" to "herdr-plugin.toml", "hermes-plugin" to "plugin.yaml").flatMap { (parent, manifest) ->
            File(repo, parent).listFiles().orEmpty().filter { File(it, manifest).isFile }.map { "$parent/${it.name}" }
        }
        assertEquals(folders.sorted(), AppPlugin.entries.map { it.source }.sorted())
    }

    @Test fun eachHasTheIdOfItsManifestAndNamesEveryFileThatItRuns() {
        for (p in AppPlugin.entries) {
            assertTrue(p.key, Regex("""^(id = "|name: )${Regex.escape(p.id)}"?$""", RegexOption.MULTILINE).containsMatchIn(manifest(p)))
            assertNotNull(p.key, manifestVersion(manifest(p)))
            val code = File(repo, p.source).listFiles().orEmpty().filter { it.isFile && it.extension in setOf("py", "toml", "yaml", "md") }.map { it.name }
            assertEquals(p.key, code.sorted(), p.files.sorted())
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
            for (setting in p.settings) assertTrue("${p.key} turns on ${setting.label}", setting.label in row)
            assertEquals(p.key, p.settings.isEmpty(), "No setting" in row)
        }
        assertTrue("the notice is there word for word", com.billmongan.herdrdroid.herdr.ApprovalNotice.DEFAULT in section)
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
            for (part in p.settings.map { "This also turns on, for Desk: ${it.label}. ${it.does}" } + p.files + listOf("Desk", "as dev", p.folder, if (p.host == PluginHost.HERDR) "herdr plugin link ${p.folder}" else "hermes plugins enable"))
                assertTrue("$part in $text", part in text)
        }
        val own = pluginConfirmation(AppPlugin.APPROVALS, PluginAct.UPDATE, PluginState.Installed("0.9.0", true, own = "/work/mine", newer = "1.0.0"), "Desk", "dev", "1.0.0")
        assertTrue(own, "your own copy now, in /work/mine" in own)
        assertFalse("an update turns on nothing", "turns on" in own)
        val changed = PluginState.Installed("1.0.0", true, newer = "1.2.0", changed = true)
        val board = pluginConfirmation(AppPlugin.BOARD, PluginAct.UPDATE, changed, "Desk", "dev", "1.2.0")
        for (part in listOf("was changed on Desk", "keeps the changed files in a folder named backup", "still writes \"todo\" gets \"backlog\"")) assertTrue(board, part in board)
        assertFalse("no backup of a folder that is not written to", "named backup" in pluginConfirmation(AppPlugin.BOARD, PluginAct.UPDATE, changed.copy(own = "/work/mine"), "Desk", "dev", "1.2.0"))
        assertTrue("This also turns off, for Desk: Tell agents how you answer." in pluginConfirmation(AppPlugin.APPROVALS, PluginAct.REMOVE, changed, "Desk", "dev", "1.0.0"))
    }

    @Test fun everyVersionOfTheProgramFilesIsInTheListOfShippedOnes() {
        val shipped = File(repo, "herdr-plugin/shipped.sha256").readLines()
        val missing = AppPlugin.entries.flatMap { p -> p.program.map { "${sha256(File(repo, "${p.source}/$it").readBytes())} ${p.key}/$it" } } - shipped.toSet()
        assertEquals("add these lines to herdr-plugin/shipped.sha256", emptyList<String>(), missing)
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
        val roots = mapOf(AppPlugin.BOARD to File(repo, "herdr-plugin/board").path, AppPlugin.COGLOAD to "/no/such/folder")
        val run = ProcessBuilder("sh", "-c", pluginHashCommand(roots)).start()
        val got = parseHashes(run.inputStream.bufferedReader().readText())
        assertEquals(mapOf(AppPlugin.BOARD to AppPlugin.BOARD.program.associateWith { sha256(File(repo, "herdr-plugin/board/$it").readBytes()) }), got)
    }
}
