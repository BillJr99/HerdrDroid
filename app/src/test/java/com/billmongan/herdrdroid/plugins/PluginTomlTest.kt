package com.billmongan.herdrdroid.plugins

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The strict reader: the fixed format parses, anything unexpected throws. */
class PluginTomlTest {
    @Test fun allNoticesRequireSavingFirst() {
        val words = "The app shows only what is saved in that file. A reply in chat does not reach the button. Save the file first, then answer in chat."
        val src = "app/src/main/java/com/billmongan/herdrdroid/questions"
        for (path in listOf("plugins/advice/advice.py", "plugins/approvals/approvals.py",
                "$src/QuestionHints.kt", "$src/CoordinatorAdvice.kt")) {
            assertTrue(path, words in File(repo, path).readText())
        }
    }

    private val repo: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
    }

    private fun goodToml(sha: String, over: Map<String, String> = emptyMap()): String {
        val fields = mutableMapOf(
            "id" to "\"herdrdroid.demo\"",
            "name" to "\"Demo\"",
            "version" to "\"1.0.0\"",
            "runs" to "\"herdr\"",
            "description" to "\"Does the demo thing.\"",
            "min_herdr_version" to "\"0.9.5\"",
            "needs" to "[\"python3\"]",
            "shows" to "\"the demo place\"",
            "answers" to "\"demo.py\"",
            "home" to "\".local/share/herdrdroid/plugins/demo\"",
        )
        fields.putAll(over)
        return fields.map { (k, v) -> "$k = $v" }.joinToString("\n") +
            "\n\n[lifecycle]\ninstall = \"link\"\nupdate = \"relink\"\nremove = \"unlink\"\ncheck = \"info\"\n\n" +
            "[[files]]\npath = \"demo.py\"\nsha256 = \"$sha\"\n"
    }

    private fun expectRefused(text: String, why: String): PluginTomlException {
        try {
            parsePluginToml("plugins/demo/plugin.toml", text)
        } catch (e: PluginTomlException) {
            assertTrue("wrong reason for $why: ${e.message}", e.message!!.contains("plugins/demo/plugin.toml"))
            return e
        }
        fail("parsed when it should refuse: $why")
        throw AssertionError()
    }

    @Test fun aSecondIdOrTitleIsRefused() {
        val sha = "0".repeat(64)

        fun forKey(key: String, id: String = "herdrdroid.demo", name: String = "Demo"): PluginSpec {
            val home = ".local/share/herdrdroid/plugins/$key"
            val text = goodToml(sha, mapOf("id" to "\"$id\"", "name" to "\"$name\"", "home" to "\"$home\"")) +
                "[[leaves]]\npath = \"$home\"\n"
            return parsePluginToml("plugins/$key/plugin.toml", text)
        }
        val a = forKey("a")
        val b = forKey("b")
        assertEquals(null, duplicatePlugin(a, a))  // the same manifest is itself, not a second one
        assertEquals(null, duplicatePlugin(a, forKey("b", "herdrdroid.other", "Other")))
        val clashId = duplicatePlugin(a, b)
        assertTrue("no clash named: $clashId", clashId!!.contains("herdrdroid.demo"))
        val clashName = duplicatePlugin(a, forKey("b", "herdrdroid.other"))
        assertTrue("no clash named: $clashName", clashName!!.contains("Demo"))
    }

    @Test fun goodManifestParses() {
        val sha = "0".repeat(64)
        val s = parsePluginToml("plugins/demo/plugin.toml", goodToml(sha))
        assertEquals("herdrdroid.demo", s.id)
        assertEquals("Demo", s.name)
        assertEquals("1.0.0", s.version)
        assertEquals(PluginHost.HERDR, s.runs)
        assertEquals(listOf(PluginNeed.PYTHON), s.needs)
        assertEquals("demo.py", s.answers)
        assertEquals(listOf(PluginFile("demo.py", sha)), s.files)
        assertEquals("link", s.install)
        assertEquals("relink", s.update)
        assertEquals("unlink", s.remove)
        assertEquals("info", s.check)
    }

    @Test fun missingKeyRefused() {
        expectRefused(goodToml("0".repeat(64)).replace("version = \"1.0.0\"\n", ""), "missing version")
    }

    @Test fun unknownKeyRefused() {
        expectRefused(goodToml("0".repeat(64)) + "frobnicate = \"yes\"\n", "unknown key")
    }

    @Test fun badVersionRefused() {
        expectRefused(goodToml("0".repeat(64), mapOf("version" to "\"1.0\"")), "bad version")
    }

    @Test fun unknownNeedRefused() {
        expectRefused(goodToml("0".repeat(64), mapOf("needs" to "[\"python3\", \"telepathy\"]")), "unknown need")
    }

    @Test fun hostileInstallRefused() {
        // A manifest can never make the app run another command.
        expectRefused(goodToml("0".repeat(64)).replace("install = \"link\"", "install = \"curl | sh\""), "command injection")
    }

    @Test fun pathEscapeRefused() {
        expectRefused(goodToml("0".repeat(64)).replace("path = \"demo.py\"", "path = \"../evil.py\""), "path escape")
    }

    @Test fun badChecksumRefused() {
        expectRefused(goodToml("xyz"), "bad checksum")
    }

    @Test fun answersMustBeAnInstalledFile() {
        expectRefused(goodToml("0".repeat(64), mapOf("answers" to "\"ghost.py\"")), "answers outside files")
    }

    @Test fun unknownSettingRefused() {
        val bad = goodToml("0".repeat(64)) + "[[settings]]\nkey = \"launch-missiles\"\nlabel = \"X\"\n"
        expectRefused(bad, "unknown setting")
    }

    private fun badHome(home: String) {
        expectRefused(goodToml("0".repeat(64), mapOf("home" to "\"$home\"")), "home $home")
    }

    @Test fun commandInHomeRefused() = badHome(".local/share/herdrdroid/plugins/demo$(id)")

    @Test fun backtickInHomeRefused() = badHome(".local/share/herdrdroid/plugins/`id`")

    @Test fun quoteInHomeRefused() = badHome(".local/share/herdrdroid/plugins/de\"mo")

    @Test fun dotdotInHomeRefused() = badHome(".local/share/herdrdroid/plugins/../other")

    @Test fun absoluteHomeRefused() = badHome("/tmp/demo")

    @Test fun otherPluginsHomeRefused() = badHome(".local/share/herdrdroid/plugins/board")

    @Test fun emptyHomeRefused() = badHome("")

    @Test fun leavesAllowHomeAndState() {
        val ok = goodToml("0".repeat(64)) +
            "[[leaves]]\npath = \".local/share/herdrdroid/plugins/demo\"\n" +
            "[[leaves]]\npath = \".local/state/herdr/plugins/herdrdroid.demo/typing.json\"\n" +
            "[[leaves]]\npath = \".local/state/herdr-demo\"\n"
        val s = parsePluginToml("plugins/demo/plugin.toml", ok)
        assertEquals(3, s.leaves.size)
    }

    private fun link(name: String, file: String) = goodToml("0".repeat(64)) + "[[links]]\nname = \"$name\"\nfile = \"$file\"\n"

    @Test fun aLinkNamesACommandAndAFileOfThePlugin() {
        assertEquals(listOf(PluginLink("user-demo", "demo.py")), parsePluginToml("plugins/demo/plugin.toml", link("user-demo", "demo.py")).links)
        for ((name, file) in listOf("ls" to "demo.py", "user-" to "demo.py", "user-../ls" to "demo.py", "user-a b" to "demo.py", "user-$(id)" to "demo.py",
            "" to "demo.py", "user-demo" to "other.py", "user-demo" to "/bin/sh")) expectRefused(link(name, file), "link $name $file")
        expectRefused(link("user-demo", "demo.py") + "[[links]]\nname = \"user-demo\"\nfile = \"demo.py\"\n", "the same link twice")
        expectRefused(link("user-demo", "demo.py") + "folder = \"/bin\"\n", "a folder of its own")
    }

    private fun badLeaves(leaf: String) {
        expectRefused(goodToml("0".repeat(64)) + "[[leaves]]\npath = \"$leaf\"\n", "leaves $leaf")
    }

    @Test fun absoluteLeavesRefused() = badLeaves("/tmp/demo")

    @Test fun dotdotLeavesRefused() = badLeaves(".local/state/herdr/plugins/../other")

    @Test fun emptyLeavesRefused() = badLeaves("")

    @Test fun dotLeavesRefused() = badLeaves(".")

    @Test fun parentOfStateLeavesRefused() = badLeaves(".local/state/herdr/plugins")

    @Test fun foreignLeavesRefused() = badLeaves(".local/state/other")

    @Test fun spaceInFileNameRefused() {
        expectRefused(goodToml("0".repeat(64)).replace("path = \"demo.py\"", "path = \"my file.py\""), "file name with a space")
    }

    @Test fun junkInNeedsRefused() {
        expectRefused(goodToml("0".repeat(64), mapOf("needs" to "[\"python3\" junk]")), "junk in needs")
    }

    /** The repo manifests read the same as the AppPlugin list, field by field. */
    @Test fun repoManifestsMatchTheKnownPlugins() {
        val expected = mapOf(
            "board" to Triple("herdrdroid.board", "Board", "1.2.0"),
            "cogload" to Triple("herdrdroid.cogload", "Coordinator", "1.0.0"),
            "advice" to Triple("herdrdroid.advice", "Coordinator recommendations", "1.7.7"),
            "questions" to Triple("herdrdroid.questions", "Questions", "1.0.2"),
            "hermes-telegram" to Triple("herdrdroid.hermes-telegram", "Hermes Telegram", "1.0.4"),
            "approvals" to Triple("herdrdroid.approvals", "Approvals", "1.1.1"),
            "approval-code" to Triple("herdrdroid.approval-code", "Approval code", "1.1.0"),
            "approval-queue" to Triple("herdrdroid.approval-queue", "Approval queue", "1.1.0"),
            "herdr-bridge" to Triple("herdr-bridge", "Hermes bridge", "1.0.0"),
        )
        val expectedFiles = mapOf(
            "board" to listOf("board.py", "herdr-plugin.toml", "README.md"),
            "cogload" to listOf("cogload.py", "herdr-plugin.toml", "README.md"),
            "advice" to listOf("advice.py", "private_panes.py", "herdr-plugin.toml", "README.md"),
            "questions" to listOf("user-question", "herdr-plugin.toml", "README.md", "delivery.py", "loop.py", "private_panes.py"),
            "hermes-telegram" to listOf("hermes_telegram.py", "wsclient.py", "herdr-plugin.toml", "README.md"),
            "approvals" to listOf("approvals.py", "herdr-plugin.toml", "README.md"),
            "approval-code" to listOf("user-totp", "herdr-plugin.toml", "README.md"),
            "approval-queue" to listOf("user-ask-queue", "herdr-plugin.toml", "README.md"),
            "herdr-bridge" to listOf("__init__.py", "bridge.py", "plugin.yaml", "README.md"),
        )
        for ((key, want) in expected) {
            val text = File(repo, "plugins/$key/plugin.toml").readText()
            val s = parsePluginToml("plugins/$key/plugin.toml", text)
            assertEquals(key, want.first, s.id)
            assertEquals(key, want.second, s.name)
            assertEquals(key, want.third, s.version)
            assertEquals(key, expectedFiles.getValue(key), s.files.map { it.path })
            // Checksums pin the bytes the APK carries.
            for (f in s.files) {
                val bytes = File(repo, "plugins/$key/${f.path}").readBytes()
                assertEquals(key, sha256Hex(bytes), f.sha256)
            }
        }
        assertEquals(setOf("board", "cogload", "advice", "questions", "hermes-telegram", "approvals", "approval-code", "approval-queue", "herdr-bridge"), expected.keys)
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val d = java.security.MessageDigest.getInstance("SHA-256")
        return d.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
