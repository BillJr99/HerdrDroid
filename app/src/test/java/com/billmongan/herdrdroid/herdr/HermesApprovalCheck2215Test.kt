package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.15 (the user: "pushing the button on herdrdroid does nothing"): the checks on the computer (Python, and the shell
 * check where python3 is missing) pass Hermes's real Dangerous Command panel while its countdown and composer spinner
 * tick, and still refuse a changed command. The card's guard as the app builds it, the check as the app sends it.
 */
class HermesApprovalCheck2215Test {
    private fun capture() = checkNotNull(javaClass.getResource("/captures/hd2215-hermes-approval/hermes/live.ansi")).readText()
    private val getJson = """{"result":{"pane":{"pane_id":"p1","tab_id":"t1","workspace_id":"w1","agent":"hermes","agent_status":"done","cwd":"/w","terminal_id":"term-1","scroll":{"offset_from_bottom":0}}}}"""

    private fun run(python: Boolean, guardScreen: String, live: String): Int {
        val dir = java.nio.file.Files.createTempDirectory("diag-happr").toFile()
        File(dir, "get.json").writeText(getJson)
        File(dir, "screen.txt").writeBytes(live.toByteArray())
        val herdr = File(dir, "herdr")
        herdr.writeText("#!/bin/sh\ncase \"\$2\" in get) /bin/cat '${dir.path}/get.json' ;; read) /bin/cat '${dir.path}/screen.txt' ;; *) : ;; esac\n")
        herdr.setExecutable(true)
        val p0 = detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(guardScreen)), false, "hermes")?.forCard()
        val g = CardGuard(cardOccupantDigest(JSONObject(getJson).getJSONObject("result").getJSONObject("pane")), cardGuardScreen(guardScreen, p0, "hermes"))
        val h = Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), herdr.path, Backend.TUI, null)
        val c = h.cardSendCommand("p1", CardInput.Keys(listOf("enter")), g, shellOnly = !python).let {
            if (python) it.replace(Regex("""; st=.*fi \)""", RegexOption.DOT_MATCHES_ALL), " )") else it
        }
        val p = ProcessBuilder("/bin/sh", "-c", c).apply { environment()["HOME"] = File(dir, "home").apply { mkdirs() }.path }.start()
        p.inputStream.readBytes(); p.errorStream.readBytes()
        return p.waitFor().also { dir.deleteRecursively() }
    }

    private fun cut(s: String) = replacePreviewRow(s, "\"open.*(vault|postupdate|asuna|stdio|hermes)\"", "… (choose Show full command)")

    @Test fun bothChecksPassTheTickingPanelAndRefuseAnotherCommand() {
        assumeTrue(File("/bin/sh").canExecute())
        val hasPython = listOf("/usr/bin/python3", "/bin/python3").any { File(it).canExecute() }
        for (raw in listOf(capture(), cut(capture()))) {
            val tick = raw.replace("(86286s)", "(86279s)").replace("⠼", "⠴")
            assertTrue("the fixture ticks", tick != raw)
            for (py in listOfNotNull(false, true.takeIf { hasPython })) {
                assertEquals("python=$py same", 0, run(py, raw, raw))
                assertEquals("python=$py tick", 0, run(py, raw, tick))
                assertEquals("python=$py other command", CARD_CHANGED_EXIT, run(py, raw, tick.replace("rg -i", "rm -r")))
            }
        }
    }
}

/** [s] with the preview row that starts with [start] (and its padding) replaced, the box's width kept. */
internal fun replacePreviewRow(s: String, start: String, with: String): String {
    val at = s.indexOf(start)
    check(at >= 0) { "no preview row $start" }
    var end = at + start.length
    while (end < s.length && s[end] == ' ') end++
    return s.substring(0, at) + with.padEnd(end - at) + s.substring(end)
}
