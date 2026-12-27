package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.12 (the user, 2026-11-28: approving Oh My Pi's tool approval from the card says the question was
 * updated, or already sent, and only goes through after several tries): the card and its guard are
 * the approval box itself ("╭─ Allow tool: bash ─", its Command, its options, its footer), so the
 * spinner, the running times, a running tool's output and the "⎋ …" row around it never stop an
 * answer, while a changed command, option or highlight still does. "type to deny and steer": any text
 * typed into the box denies the tool, so an option is only ever sent as keys.
 */
class OmpApproval2212Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val synthetic = res("/screens/omp/synthetic-2.2.8-approval/approval-three.ansi")
    private val lab = res("/screens/omp/live-2026-11-28-approval/lab-bash-approval.ansi")
    private val labRecent = res("/screens/omp/live-2026-11-28-approval/lab-bash-approval.recent.txt")

    private fun card(s: String) = checkNotNull(detectPrompt(stripAnsi(s), true, "omp")) { "no card" }

    /** The status row's spinner frame and running time, one step on. */
    private fun spin(s: String, n: Int) = Regex("([⠀-⣿]) ([0-9]+)([smh])").replace(s) { m ->
        "${(m.groupValues[1][0] + n)} ${m.groupValues[2].toInt() + n}${m.groupValues[3]}"
    }

    /** Everything around the box that Oh My Pi redraws while the box waits, n steps on. */
    private fun around(s: String, n: Int) = spin(s, n)
        .replace("elapsed 3m46s", "elapsed 3m${46 + n}s")
        .replace("first 5", "first ${5 + n}")
        .replace("⎋ Finding build tool", if (n % 2 == 1) "⎋ Working…" else "⎋ Finding build tool")
        .replace("The demo folder has", if (n % 2 == 1) "The demo folders have" else "The demo folder has")

    @Test fun theApprovalCardIsTheSameDialogAsItsSurroundingsTick() {
        for ((name, s) in listOf("synthetic" to synthetic, "lab" to lab)) {
            val a = card(s)
            assertEquals(name, listOf("Approve", "Approve bash for this session", "Deny"), a.choices.filter { ':' !in it.keys }.map { it.label })
            for (n in 1..3) {
                val b = around(s, n)
                assertNotEquals("$name $n", s, b)
                assertTrue("$name $n: the same card", cardAnswerStillFits(a.forCard(), card(b).forCard()))
            }
        }
    }

    @Test fun theCardFromTheRecentReadFitsTheOneFromTheLiveScreen() {
        val shown = checkNotNull(detectPrompt(labRecent, true, "omp"))
        assertTrue(cardAnswerStillFits(shown.forCard(), card(lab).forCard()))
    }

    @Test fun theGuardIsTheApprovalBoxOnly() {
        for ((name, s) in listOf("synthetic" to synthetic, "lab" to lab)) {
            val p = card(s)
            val guard = cardGuardScreen(s, p, "omp")
            assertTrue("$name: $guard", guard.startsWith("r:"))
            for (n in 1..3) assertTrue("$name tick $n", cardGuardScreenMatches(around(s, n), guard, "omp"))
            assertFalse("$name command", cardGuardScreenMatches(s.replace("Command: ", "Command: echo hi; "), guard, "omp"))
            assertFalse("$name option", cardGuardScreenMatches(s.replace("Approve bash for this session", "Approve bash for this sessiom"), guard, "omp"))
            assertFalse("$name highlight", cardGuardScreenMatches(s.replace("❯ Approve", "  Approve").replace("  Deny", "❯ Deny"), guard, "omp"))
            assertFalse("$name a row under the box", cardGuardScreenMatches(s + "\nmore", guard, "omp"))
        }
    }

    @Test fun bothChecksOnTheComputerLetTheFirstTapGo() {
        val hasPython = listOf("/usr/bin/python3", "/bin/python3").any { File(it).canExecute() }
        for (python in listOfNotNull(false, true.takeIf { hasPython })) {
            for ((name, s) in listOf("synthetic" to synthetic, "lab" to lab)) {
                assertEquals("$name python=$python same", 0, runCheck(python, s, s))
                for (n in 1..2) assertEquals("$name python=$python tick $n", 0, runCheck(python, s, around(s, n)))
                assertEquals("$name python=$python command", CARD_CHANGED_EXIT, runCheck(python, s, s.replace("Command: ", "Command: echo hi; ")))
                assertEquals("$name python=$python highlight", CARD_CHANGED_EXIT,
                    runCheck(python, s, s.replace("❯ Approve", "  Approve").replace("  Deny", "❯ Deny")))
            }
        }
    }

    @Test fun anOptionIsNeverTypedIntoTheBox() {
        val p = card(lab)
        assertTrue(p.ompApproval)
        for (c in p.choices.filter { ':' !in it.keys }) assertNotNull(c.label, menuKeys(p, c))
        // Without a highlight the keys can't be worked out: nothing may be typed in their place.
        val lost = card(lab.replace("❯ Approve", "  Approve"))
        for (c in lost.choices.filter { ':' !in it.keys }) {
            assertNull(menuKeys(lost, c))
            assertFalse(c.label, cardMayTypeChoice(lost, c))
        }
    }

    // ---- the checks on the computer, as CardRegion228Test runs them.

    private val getJson = """{"result":{"pane":{"pane_id":"p1","tab_id":"t1","workspace_id":"w1","agent":"omp","agent_status":"blocked","cwd":"/w","terminal_id":"term-1","scroll":{"offset_from_bottom":0}}}}"""

    internal fun runCheck(python: Boolean, guardScreen: String, live: String): Int {
        val sh = listOf("/bin/sh", "/usr/bin/sh").map { File(it) }.firstOrNull { it.canExecute() }
        assumeTrue(sh != null)
        val dir = java.nio.file.Files.createTempDirectory("hd2212-omp-approval").toFile()
        try {
            File(dir, "get.json").writeText(getJson)
            File(dir, "screen.txt").writeBytes(live.toByteArray())
            val herdr = File(dir, "herdr")
            herdr.writeText("#!/bin/sh\ncase \"\$2\" in get) /bin/cat '${dir.path}/get.json' ;; read) /bin/cat '${dir.path}/screen.txt' ;; *) : ;; esac\n")
            herdr.setExecutable(true)
            val g = CardGuard(cardOccupantDigest(JSONObject(getJson).getJSONObject("result").getJSONObject("pane")),
                cardGuardScreen(guardScreen, card(guardScreen), "omp"))
            val h = Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), herdr.path, Backend.TUI, null)
            val c = h.cardSendCommand("p1", CardInput.Keys(listOf("enter")), g, shellOnly = !python).let {
                if (python) it.replace(Regex("""; st=.*fi \)""", RegexOption.DOT_MATCHES_ALL), " )") else it
            }
            val p = ProcessBuilder(sh!!.path, "-c", c).apply { environment()["HOME"] = File(dir, "home").apply { mkdirs() }.path }.start()
            val out = p.inputStream.readBytes().toString(Charsets.UTF_8); p.errorStream.readBytes()
            val exit = p.waitFor()
            val lines = out.lines().map { it.trim() }
            if (exit == CARD_CHANGED_EXIT) assertTrue(out, CARD_REFUSED_MARK in lines && CARD_PASSED_MARK !in lines)
            if (exit == 0) assertTrue(out, CARD_PASSED_MARK in lines && CARD_REFUSED_MARK !in lines)
            return exit
        } finally {
            dir.deleteRecursively()
        }
    }
}
