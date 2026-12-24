package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.notify.alertBody
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20, first review of cards hd2220-junie-approval-card and hd2220-freehand-picker-card: a card names what it approves,
 * never guesses where the agent's focus is, and a live dialog the app can't read still shows as needing you.
 *
 * The Junie screens in screens/junie/captured-2.2.20 were recorded from a live Junie 26.12.2 (only the home folder and the
 * project folder are renamed). Freehand screens written out here are SIMULATED from tui.py picker_body of Freehand 0.1.5.
 */
class DialogSafety2220Test {
    private fun screen(name: String) = requireNotNull(javaClass.getResource("/screens/$name")) { name }.readText()
    private fun junie(name: String) = screen("junie/captured-2.2.20/$name.ansi")
    private fun read(text: String, agent: String) = detectPrompt(text, blocked = true, agent = agent)
    private fun labels(p: Prompt?) = p?.choices?.map { it.label }

    /** A card with its options. */
    private fun answerable(name: String, text: String, agent: String): Prompt {
        val p = requireNotNull(read(text, agent)) { "$name: no card" }
        assertFalse("$name points to the terminal: ${p.question}", p.terminalReview)
        assertTrue("$name has no options", p.choices.size >= 2)
        return p
    }

    /** No option is offered, and the pane still shows as needing you, with an alert. */
    private fun onlyInTerminal(name: String, text: String, agent: String) {
        for (blocked in listOf(true, false)) {
            val p = requireNotNull(detectPrompt(text, blocked, agent)) { "$name: nothing shows (blocked=$blocked)" }.forCard()
            assertTrue("$name offers ${labels(p)}", p.terminalReview && p.choices.isEmpty())
            assertTrue("$name shows no rows of the dialog", p.region.orEmpty().any { it.isNotBlank() })
            assertEquals("$name has alert buttons", emptyList<Any>(), alertPlan(p, agent).buttons)
            assertTrue("$name does not say why", alertBody(p).contains("terminal"))
        }
        val pane = Pane("p", "t", "w", agent, Status.IDLE, agent, "/home/user", terminalId = "t1")
        assertEquals("$name is not shown as needing you", Status.NEEDS_YOU, markScreenNeedsYou(listOf(pane), mapOf("p" to text)).single().status)
        assertTrue("$name does not wake the status watcher", Regex(requireNotNull(extraScreenWakeRegex(agent))).containsMatchIn(stripAnsi(text)))
    }

    // ---- Junie H1: the command is part of the question.

    private fun approval(command: String, pattern: String) = """
   > Do the next step

   ! Trying to run $command

   ────────────────────────────────────────────────────────

     Allow running this command?

   → Allow once
     Always allow ("$pattern")
     Deny
   >  Or reject with a reason
"""

    @Test fun anAnswerForOneJunieCommandNeverFitsAnother() {
        val a = answerable("ls", approval("ls docs", "ls *"), "junie")
        val b = answerable("push", approval("git push --force origin main", "git push *"), "junie")
        val sameOptions = answerable("other ls", approval("ls /", "ls *"), "junie")
        for (other in listOf(b, sameOptions)) {
            assertNotEquals(alertIdentity(a), alertIdentity(other))
            assertFalse(cardAnswerStillFits(a, other))
        }
        assertTrue(cardAnswerStillFits(a, answerable("again", approval("ls docs", "ls *"), "junie")))
        assertTrue(alertBody(a), alertBody(a).contains("ls docs"))
        assertTrue(alertBody(b), alertBody(b).contains("git push --force origin main"))
        assertEquals("Always allow (\"git push *\")", b.choices[1].label)
    }

    @Test fun aCommandWithTwoSpacesIsNotTheOneWithOne() {
        val one = answerable("one", approval("rm 'a b'", "rm *"), "junie")
        val two = answerable("two", approval("rm 'a  b'", "rm *"), "junie")
        assertFalse(cardAnswerStillFits(one, two))
        assertEquals("rm 'a  b'", two.parts?.command)
    }

    @Test fun recordedJunieApprovalsNameWhatTheyAllow() {
        val run = answerable("run", junie("run"), "junie")
        assertEquals(listOf("Allow once", "Deny", "Or reject with a reason"), labels(run))
        assertEquals("touch /tmp/junie-check-a && ls -l /tmp/junie-check-a", run.parts?.command)
        val lines = answerable("multiline", junie("multiline-whole"), "junie")
        assertEquals("printf 'one  two' > /tmp/junie-check-c\necho done\n\ncat /tmp/junie-check-c", lines.parts?.command)
        val long = requireNotNull(answerable("long", junie("long-whole"), "junie").parts?.command)
        assertTrue(long, long.startsWith("touch /tmp/junie-check-x && echo one") && long.endsWith("fifteen sixteen"))
        val mid = answerable("46 columns", junie("run-mid-whole"), "junie")
        assertEquals("touch\n/tmp/junie-check-a && ls -l\n/tmp/junie-check-a", mid.parts?.command)
        assertEquals("2", mid.selected)
        val file = "/home/user/junie-check-d.txt"
        for (size in listOf("edit", "edit-mid")) {
            val edit = answerable(size, junie(size), "junie")
            assertEquals(size, listOf("Allow once", "Allow for session (\"$file\")", "Allow for session (\"/home/user/*\")", "Deny", "Or reject with a reason"), labels(edit))
            assertTrue(size, alertBody(edit).contains(file))
        }
        assertTrue(alertBody(answerable("read", junie("read"), "junie")).contains("/usr/share/common-licenses/BSD"))
        val trust = answerable("trust", junie("trust"), "junie")
        assertTrue(alertBody(trust), alertBody(trust).contains("/home/user/Documents/workspace/active/sample-junie-card-check/proj"))
        assertEquals("2", answerable("trust, second row", junie("trust-second"), "junie").selected)
    }

    @Test fun twoTrustQuestionsForTwoFoldersAreDifferent() {
        val a = answerable("trust", junie("trust"), "junie")
        val b = answerable("other", junie("trust").replace("card-check/proj", "card-check/copy"), "junie")
        assertNotEquals(alertIdentity(a), alertIdentity(b))
        assertFalse(cardAnswerStillFits(a, b))
    }

    /** The spinner and the running time over a file's dialog move by themselves. */
    @Test fun aJunieEditIsTheSameQuestionOnTheNextRead() {
        val a = answerable("16 s", junie("edit"), "junie")
        val b = answerable("53 s", junie("edit-later"), "junie")
        assertEquals(alertIdentity(a), alertIdentity(b))
        assertTrue(cardAnswerStillFits(a, b))
        assertTrue("the check before the keys would refuse at every tick of the spinner",
            cardGuardScreenMatches(junie("edit-later"), cardGuardScreen(junie("edit"), a, "junie"), "junie"))
        val other = junie("edit-later").replace("junie-check-d.txt", "junie-check-e.txt")
        assertFalse(cardGuardScreenMatches(other, cardGuardScreen(junie("edit"), a, "junie"), "junie"))
    }

    @Test fun aJunieApprovalThatIsNotWholeOnTheScreenGoesToTheTerminal() {
        for (name in listOf("run-narrow-cut", "multiline-cut", "edit-narrow-split", "trust-cut", "run-short", "run-reason-typed"))
            onlyInTerminal(name, junie(name), "junie")
        onlyInTerminal("no command row", approval("ls", "ls *").lines().drop(4).joinToString("\n"), "junie")
        onlyInTerminal("a tool the app does not know", approval("ls", "ls *").replace("running this command?", "running the MCP tool?"), "junie")
    }

    // ---- Junie H2: no assumed focus.

    @Test fun junieFocusIsReadNotAssumed() {
        val onReason = answerable("reason row", junie("run-on-reason"), "junie")
        assertEquals("3", onReason.selected)
        assertEquals(listOf("up", "up", "enter"), menuKeys(onReason, onReason.choices[0]))
        assertEquals("deny is Esc wherever the focus is", listOf("esc"), menuKeys(onReason, onReason.choices[1]))
        assertEquals(emptyList<String>(), moveKeys(onReason, onReason.choices[2]))
        onlyInTerminal("no focus at all", approval("ls docs", "ls *").replace("→", " "), "junie")
        onlyInTerminal("trust without a focus", junie("trust").replace("→", " "), "junie")
        onlyInTerminal("question without a focus", screen("junie/phantom-2218/live-question.txt").replace("→", " "), "junie")
        val onChat = answerable("chat row", junie("question-on-chat"), "junie")
        assertEquals(listOf("up", "up", "up", "up", "enter"), menuKeys(onChat, onChat.choices[0]))
    }

    // ---- Junie M1 and L1: only the dialog's own text.

    @Test fun anOlderChatLineIsNeverJuniesQuestion() {
        val text = screen("junie/phantom-2218/live-question.txt").replace("Which color do you prefer?", "Pick a color for the banner:")
        val p = answerable("color", "\n   > Can you delete the old tests?\n\n\n$text", "junie")
        assertEquals("Pick a color for the banner:", p.question)
        val narrow = answerable("33 columns", junie("question-narrow"), "junie")
        assertEquals("Which fruit do you want for the demo?", narrow.question)
        assertEquals(listOf("Apple (recommended)", "Banana Split", "Cherry", "Or type your own answer…"), labels(narrow))
        assertEquals("A dessert with extra chocolate sauce and nuts.", narrow.choices[1].description)
        assertEquals("Which size?", answerable("two questions", junie("question-tabs"), "junie").question)
    }

    @Test fun aJunieQuestionTheAppDoesNotReadStillNeedsYou() {
        for (name in listOf("question-several", "question-review", "question-typed")) onlyInTerminal(name, junie(name), "junie")
    }

    @Test fun printedTextIsNotAJunieApproval() {
        val printed = "\n     Allow running this command?\n\n     Allow once\n     Always allow (\"ls *\")\n     Deny\n"
        for (blocked in listOf(true, false)) assertNull(detectPrompt(printed, blocked, "junie")?.takeIf { it.junieDialog })
    }

    // ---- Freehand M1 and M4: the dialog's own text, and what it acts on.

    private val keys = " ↑↓ move · enter select · esc cancel"

    @Test fun anOlderChatLineIsNeverFreehandsQuestion() {
        val p = answerable("rewind", """ › Can you delete the old tests?

 ╰─ ✓ Worked for 4s

 Rewind to before “fix the build”

 ❯ Restore code and conversation  2 files and everything from this message on
   Restore conversation           keep the files as they are
   Never mind

$keys""", "freehand")
        assertEquals("Rewind to before “fix the build”", p.question)
        assertEquals(listOf("Restore code and conversation", "Restore conversation", "Never mind"), labels(p))
        assertEquals("2 files and everything from this message on", p.choices[0].description)
        onlyInTerminal("a cut message", """ › Can you delete the old tests?

 Rewind to before “Can you delete…”

 ❯ Restore conversation
   Never mind

$keys""", "freehand")
    }

    private fun undo(files: String) = """ › /undo
  Restore the files to how they were before “tidy up”:
$files

 Undo these changes?

 ❯ No, keep them
   Yes, restore these files

$keys"""

    @Test fun freehandsCardsNameTheFilesAndTheFolder() {
        val a = answerable("undo", undo("    remove (added)    note.txt"), "freehand")
        val b = answerable("undo", undo("    restore           main.py"), "freehand")
        assertTrue(alertBody(a), alertBody(a).contains("note.txt"))
        assertNotEquals(alertIdentity(a), alertIdentity(b))
        assertFalse(cardAnswerStillFits(a, b))
        for (size in listOf("wide", "mid", "narrow")) {
            val recorded = answerable(size, screen("freehand/captured-2.2.20/undo-$size.ansi"), "freehand")
            assertTrue(size, alertBody(recorded).contains("note.txt"))
            assertFalse("$size shows an older answer", alertBody(recorded).contains("Kept."))
            val trust = answerable(size, screen("freehand/captured-2.2.20/trust-$size.ansi"), "freehand")
            assertTrue(size, alertBody(trust).filterNot { it.isWhitespace() }.contains("freehand-picker-check/kite"))
        }
        onlyInTerminal("the list is off the screen", undo("    restore           main.py").lines().drop(2).joinToString("\n"), "freehand")
        onlyInTerminal("the list goes on", undo("    restore           main.py\n  … 12 more"), "freehand")
        // Five rows leave no room for the folder.
        onlyInTerminal("no folder", screen("freehand/captured-2.2.20/trust-short.ansi"), "freehand")
    }

    // ---- Freehand M2: a label that may be wrapped.

    @Test fun aWrappedFreehandLabelIsNeverTwoOptions() {
        onlyInTerminal("sign-in at 44 columns", """ Sign in

   Paste an OpenAI API key
     for GPT models
   Paste an Anthropic API key
     for Claude models; kept the same way
   Another service: OpenRouter, DeepSeek,
   Gemini…
     paste its API key; or a gateway or
     local server
 ❯ Continue with GitHub Copilot             
     asks GitHub for a code                 

$keys""", "freehand")
        onlyInTerminal("wide characters at 30 columns", """ Rewind

 ❯ 修复构建并运行所有测试然后 
   提交更改
   second message

 ↑↓ move · enter select · es…""", "freehand")
        onlyInTerminal("two spaces at 30 columns", """ Rewind

 ❯ Fix the build.  Then run   
   tests
   second message

 ↑↓ move · enter select · es…""", "freehand")
        onlyInTerminal("put back at 32 columns", """ Put back your changes to a.tx…

 ❯ No, undo the last turn       
   instead
   Yes, put them back

 ↑↓ move · enter select · esc…""", "freehand")
    }

    @Test fun shortFreehandLabelsAreStillOptions() {
        val effort = answerable("effort at 30 columns", """ Reasoning effort

   low
   medium
 ❯ high    current            
   xhigh

 ↑↓ move · enter select · es…""", "freehand")
        assertEquals(listOf("low", "medium", "high", "xhigh"), labels(effort))
        assertEquals(listOf("up", "up", "enter"), menuKeys(effort, effort.choices[0]))
        val spaced = answerable("two spaces in a wide pane", """ Rewind

 ❯ Fix the build.  Then run the tests                         
   a longer second message than the first one has

$keys""", "freehand")
        assertEquals("Fix the build.  Then run the tests", spaced.choices[0].label)
    }

    // ---- Freehand M3: a live picker never shows as idle; L2: the counter; L3: an empty chosen row.

    @Test fun aShortPaneWithAWholeFolderIsACardAndACutFolderNeedsTheTerminal() {
        fun short(folder: String) = """ Do you trust the files in t…
 $folder
 ❯ Yes, I trust this folder
   No
 1 of 2
 ↑↓ move · enter select · es…"""
        val p = answerable("compact", short("/home/user/project Either w…"), "freehand")
        assertTrue(alertBody(p), alertBody(p).contains("/home/user/project"))
        onlyInTerminal("compact, long folder", short("/home/user/a-much-longer-fo…"), "freehand")
    }

    @Test fun aLongFreehandListCountsItsOwnRows() {
        val p = answerable("model", (3..12).joinToString("\n", " Model\n\n", "\n   8 of 15\n\n ↑↓ move · enter select · es…") {
            (if (it == 8) " ❯ " else "   ") + "model-$it" }, "freehand")
        assertFalse("${labels(p)}", labels(p)!!.any { " of " in it })
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices.single { it.label == "model-9" }))
    }

    @Test fun anEmptyChosenFreehandRowIsNotTheFirstOption() = onlyInTerminal("empty row", """ Rewind

   first message
 ❯                            
   third message

 ↑↓ move · enter select · es…""", "freehand")

    @Test fun anAnsweredFreehandPickerStaysHistory() {
        assertNull(detectPrompt(undo("    restore           main.py") + "\n\n  Kept.\n", false, "freehand")?.takeIf { it.freehandPicker })
        assertNotNull(read(undo("    restore           main.py"), "freehand"))
    }

    // ---- Second review (delta).

    /** M1: "Allow for session" lasts past this one request. */
    @Test fun allowForSessionAsksAgainAndIsNoAlertButton() {
        val edit = answerable("edit", junie("edit"), "junie")
        val session = edit.choices.filter { it.label.startsWith("Allow for session") }
        assertEquals(2, session.size)
        for (c in session) {
            assertTrue(c.label, approvesFromNowOn(c))
            assertNotNull(c.label, approveAllAsk(edit, c))
        }
        for (c in edit.choices - session.toSet()) assertFalse(c.label, approvesFromNowOn(c))
        val plan = alertPlan(edit, "junie")
        assertTrue("${plan.buttons}", plan.buttons.none { it.choice in session })
        assertTrue("${plan.inApp}", session.all { c -> c.label in plan.inApp })
        assertTrue("${plan.buttons}", plan.buttons.any { it.choice?.label == "Allow once" } && plan.buttons.any { it.choice?.label == "Deny" })
    }

    private fun shallI(first: String, about: String = "go on", over: String = "\n   > Tidy up the server\n\n\n") = """$over
     $first

     Shall I continue?

   → ○ Yes
       $about
     ○ No
       stop here

     >  Or type your own answer…
     ────────────────────────────────────────────────
     Chat about this

     enter / space to select
     esc to cancel
"""

    /** M2: every paragraph and description is part of the question. */
    @Test fun aJunieQuestionIsAllItsParagraphs() {
        val a = answerable("database", shallI("Drop the production database?"), "junie")
        val b = answerable("logs", shallI("Delete the old log files?"), "junie")
        assertEquals("Shall I continue?", a.question)
        assertTrue(alertBody(a), alertBody(a).contains("Drop the production database?"))
        assertNotEquals(alertIdentity(a), alertIdentity(b))
        assertFalse(cardAnswerStillFits(a, b))
        val c = answerable("other description", shallI("Drop the production database?", about = "and empty the backups"), "junie")
        assertNotEquals(alertIdentity(a), alertIdentity(c))
        assertFalse(cardAnswerStillFits(a, c))
        assertFalse("an older prompt is in the question", alertBody(a).contains("Tidy up the server"))
        assertFalse(alertBody(a), alertBody(a).contains("terminal"))
        val cut = answerable("no start on the screen", shallI("Drop the production database?", over = ""), "junie")
        assertTrue(alertBody(cut), alertBody(cut).contains("More may stand above this in the terminal."))
        val tabs = answerable("two questions", junie("question-tabs"), "junie")
        assertFalse(alertBody(tabs), alertBody(tabs).contains("Summary") || alertBody(tabs).contains("so I know which options"))
    }

    private fun fileDialog(rows: String, title: String, pattern: String) = """
   > Do the next step

$rows

   ────────────────────────────────────────────────────────

     $title

   → Allow once
     Allow for session ("$pattern")
     Deny
   >  Or reject with a reason
"""

    /** M3: the file on the card is the one the options allow. */
    @Test fun aJunieFileThatTheOptionsDoNotNameGoesToTheTerminal() {
        val a = "   ⠇ Editing /home/user/a.txt +2  15s"
        val b = "   ⠇ Editing /home/user/b.txt +1  3s"
        val changes = "Allow changes in this file?"
        assertEquals("Editing /home/user/a.txt +2", answerable("a", fileDialog(a, changes, "/home/user/a.txt"), "junie").parts?.command)
        onlyInTerminal("the options allow a, the row says b", fileDialog("$a\n$b", changes, "/home/user/a.txt"), "junie")
        onlyInTerminal("reading under a change title", fileDialog(b.replace("Editing", "Reading"), changes, "/home/user/b.txt"), "junie")
        onlyInTerminal("editing under a view title", fileDialog(b, "Allow viewing files?", "/home/user/b.txt"), "junie")
    }

    private fun models(keyRow: String) = (1..10).joinToString("\n", " Model\n\n", "\n   1 of 15\n\n $keyRow") { (if (it == 1) " ❯ " else "   ") + "model-$it" }

    /** M4: the keys row of a list that filters, whole or cut at any width. */
    @Test fun freehandsFilterKeysRowIsAKeysRow() {
        val whole = "↑↓ move · enter select · esc cancel · type to filter"
        val rows = listOf(whole) + ("↑↓ move · ent".length until whole.length).map { whole.take(it) + "…" }
        for (row in rows) {
            val p = answerable(row, models(row), "freehand")
            assertTrue(row, p.freehandPicker)
            assertEquals(row, (1..10).map { "model-$it" }, labels(p))
            assertTrue("$row does not wake the status watcher", Regex(requireNotNull(extraScreenWakeRegex("freehand"))).containsMatchIn(models(row)))
        }
        assertNull(detectPrompt(models("↑↓ move · enter select · esc back · type to filter"), false, "freehand")?.takeIf { it.freehandPicker })
        onlyInTerminal("trust at 16 columns", """ Do you trust…

 /home/user/pro
 ject
 Either way,
 commands run
 with your
 permissions

 ❯ Yes, I trust 
   this folder
   No

 ↑↓ move · ent…""", "freehand")
    }

    /** L2: a half-drawn dialog is being read, not unreadable, until a second read agrees. */
    @Test fun oneReadNeverSaysOpenTheTerminal() {
        for ((agent, text) in listOf("junie" to junie("run-narrow-cut"), "freehand" to screen("freehand/captured-2.2.20/trust-short.ansi"))) {
            val p = requireNotNull(read(text, agent)).forCard()
            assertTrue(agent, p.terminalReview)
            val gate = QuestionConfirm()
            val first = gate.decide("p", questionRead(text, p, agent, null, true))
            val early = requireNotNull(shownCard(p, CardDecision(p, first), agent))
            assertTrue("$agent: ${early.question}", early.readingQuestion && !early.question.contains("Open the terminal"))
            assertTrue("$agent: the alert speaks too early", requireNotNull(alertCard(p, confirmed = false, agent = agent)).readingQuestion)
            val second = gate.decide("p", questionRead(text, p, agent, null, true))
            assertEquals(agent, p, shownCard(p, CardDecision(p, second), agent))
        }
        // The half-drawn read, then the whole dialog: the terminal is never named.
        val whole = approval("ls docs", "ls *")
        val half = whole.replace("→", " ")
        val gate = QuestionConfirm()
        val seen = listOf(half, whole, whole).map { text ->
            val p = requireNotNull(read(text, "junie")).forCard()
            requireNotNull(shownCard(p, CardDecision(p, gate.decide("p", questionRead(text, p, "junie", null, true))), "junie"))
        }
        assertTrue("${seen.map { it.question }}", seen.none { it.terminalReview && !it.readingQuestion })
        assertEquals(listOf("Allow once", "Always allow (\"ls *\")", "Deny", "Or reject with a reason"), labels(seen.last()))
    }

    /** 2.3.2: a number too big to be a place in the list threw. */
    @Test fun aFreehandCountTooBigToBeOneIsNotRead() {
        for (count in listOf("99999999999 of 15", "1 of 99999999999")) detectFreehandPicker(" Model\n ❯ model-1\n   model-2\n $count\n ↑↓ move · enter select · es…")
    }

    /** L3: a list that does not show all its options says so. */
    @Test fun aFreehandListThatShowsAPartSaysSo() {
        val p = answerable("short", " Model\n ❯ model-1\n   model-2\n 1 of 15\n ↑↓ move · enter select · es…", "freehand")
        assertTrue(alertBody(p), alertBody(p).contains("1 to 2 of 15"))
        assertFalse(alertBody(answerable("whole", " Effort\n ❯ low\n   high\n 1 of 2\n ↑↓ move · enter select · es…", "freehand")).contains(" of 2"))
    }

    // ---- Third review.

    private fun picker(title: String, vararg options: String, over: String = "") = over + " $title\n\n" +
        options.withIndex().joinToString("\n") { (i, o) -> if (i == 0) " ❯ $o".padEnd(80) else "   $o" } + "\n\n$keys"

    /** L4: an option that changes files, the conversation or a sign-in has no alert button and needs a second tap. */
    @Test fun freehandsChangesNeedASecondTap() {
        val changed = "  note.txt changed after the agent edited it.\n\n"
        val cases = listOf(
            undo("    restore           main.py") to listOf("Yes, restore these files"),
            picker("Overwrite those changes too?", "No, keep my changes", "Yes, overwrite them", over = changed) to listOf("Yes, overwrite them"),
            picker("Put back your changes to a.txt that the rewind replaced?", "No, undo the last turn instead", "Yes, put them back") to listOf("Yes, put them back"),
            picker("Delete “old chat”?", "No, keep it", "Yes, delete it") to listOf("Yes, delete it"),
            picker("Rewind to before “fix the build”", "Restore code and conversation", "Restore conversation", "Restore code", "Never mind") to
                listOf("Restore code and conversation", "Restore conversation", "Restore code"),
            picker("Remove which credential?", "OpenAI API key", "All of them") to listOf("OpenAI API key", "All of them"),
            picker("Use Anthropic for new sessions?", "Yes", "No") to listOf("Yes"),
            picker("Keep the GitHub sign-in in a file?", "Continue", "Cancel") to listOf("Continue"),
            picker("Keep the Git…", "Continue", "Cancel") to listOf("Continue"),
        )
        for ((text, changes) in cases) {
            val p = answerable(changes[0], text, "freehand")
            assertEquals(changes, p.choices.filter { approveAllAsk(p, it) != null }.map { it.label })
            val plan = alertPlan(p, "freehand")
            assertTrue("${plan.buttons}", plan.buttons.none { it.choice?.label in changes })
            assertTrue("${plan.inApp}", plan.inApp.containsAll(changes))
        }
        val model = answerable("model", models(keys.trim()), "freehand")
        assertTrue(model.choices.none { approvesFromNowOn(it) })
    }

    /** L3: at 16 columns the question itself is cut, so the card can't name the files. */
    @Test fun aCutQuestionAboutFilesSaysTheNamesDoNotFit() {
        val text = """  note.txt
  changed after
  the agent
  edited it.

 Overwrite tho…

 ❯ No, keep my 
   changes
   Yes,
   overwrite
   them

 ↑↓ move · ent…"""
        onlyInTerminal("overwrite at 16 columns", text, "freehand")
        assertTrue(requireNotNull(read(text, "freehand")).question.contains("File names do not fit, see the terminal"))
        val short = " Overwrite tho…\n ❯ No, keep m…\n   Yes, overw…\n 1 of 2\n ↑↓ move · ent…"
        onlyInTerminal("overwrite in a short pane", short, "freehand")
    }

    /** L2: a token that the pane broke over two rows is masked whole in the alert. */
    @Test fun aTokenOverTwoRowsIsMaskedInTheAlert() {
        val head = "gh" + "p_abcdefghijklmnop"
        val p = answerable("token", shallI("Use $head\n     qrstuvwxyz0123456789 for the push?"), "junie")
        val body = alertBody(p)
        assertFalse(body, body.contains("qrstuvwxyz") || body.contains("abcdefgh"))
        // Both rows are equally long, so the token could go on: the one word after it is hidden too.
        assertTrue(body, body.contains("the push?"))
    }

    /** A long token in a narrow pane takes three rows or more, and its last row can be short. The tokens are made up. */
    @Test fun aTokenOverManyRowsIsMaskedInTheAlert() {
        val rows = listOf("AbCdEfGhIjKlMnOpQrStUv", "WxYz0123456789AbCdEfGh", "IjKlMnOpQrStUvWxYz0123", "qx7z")
        for (head in listOf("gh" + "p_", "github" + "_pat_")) for (used in listOf(rows.take(3), rows, rows.take(2) + rows.last())) {
            val pieces = listOf(head + used[0].drop(head.length)) + used.drop(1)
            val p = answerable("$head ${used.size}", shallI("Use\n     " + pieces.joinToString("\n     ") + "\n     for this push to main?"), "junie")
            val body = alertBody(p)
            for (piece in pieces) assertFalse("$piece in $body", body.contains(piece.takeLast(4)))
            assertTrue(body, body.contains("Use ") && body.contains("this push to main?"))
        }
        val bearer = alertBody(answerable("bearer", shallI("Send Bearer\n     " + rows.joinToString("\n     ") + "\n     to the server?"), "junie"))
        for (piece in rows) assertFalse("$piece in $bearer", bearer.contains(piece.takeLast(4)))
        // A token of a fixed length stays masked beside an ordinary word.
        val fixed = alertBody(answerable("fixed", shallI("Use ${"AK" + "IA"}0123456789ABCDEF for this push?"), "junie"))
        assertFalse(fixed, fixed.contains("ABCDEF"))
        val plain = "Please review every remaining paragraph before anything else happens here"
        assertTrue(alertBody(answerable("no token", shallI(plain), "junie")).contains(plain))
    }

    // ---- Fifth review.

    private val bullet = "\u2022"
    /** [first] over "Shall I continue?", as the alert shows it. */
    private fun alertOver(first: String) = alertBody(answerable(first, shallI(first), "junie"))
    /** No four characters in a row of [token] after its first four show in [body]. */
    private fun assertHidden(token: String, body: String) {
        for (i in 4..token.length - 4) assertFalse("${token.substring(i, i + 4)} in $body", body.contains(token.substring(i, i + 4)))
    }
    private val madeUp = "gh" + "p_" + "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789"

    /** M-1: a bullet that the text already has is not a mask, so it hides nothing and glues nothing. */
    @Test fun aBulletBeforeATokenNeverShowsIt() {
        for (end in listOf(" for this push?", " and that one for everything afterwards?")) {
            val whole = alertOver("$bullet Use $madeUp$end")
            assertHidden(madeUp, whole)
            assertTrue(whole, whole.contains("Use "))
            val broken = alertOver("$bullet Use ${madeUp.take(18)}\n     ${madeUp.substring(18, 36)}\n     ${madeUp.drop(36)} for this push?")
            assertHidden(madeUp, broken)
            assertTrue(broken, broken.contains("Use ") && broken.contains("this push?"))
        }
        val plain = "$bullet Update the notes $bullet Don't change the \"old\" list"
        assertTrue(alertOver(plain), alertOver(plain).contains("Update the notes $bullet Don't change the \"old\" list"))
    }

    /** L-1: a quote or an apostrophe just before a token over rows does not stop the masking. */
    @Test fun aQuoteBeforeABrokenTokenDoesNotShowIt() {
        val rows = "${madeUp.take(18)}\n     ${madeUp.substring(18, 36)}\n     ${madeUp.drop(36)}"
        for (before in listOf("Don't use", "Use the \"deploy\" token", "It's Bill's", "Send 'this' Bearer", "Use \"")) {
            assertHidden(madeUp, alertOver("$before $rows for this push?"))
        }
        val plainValue = madeUp.drop(4)
        assertHidden(plainValue, alertOver("Don't send \"this\" Bearer ${plainValue.take(16)}\n     ${plainValue.drop(16)} today"))
    }

    /** What plain masking hides stays hidden when the word that names it sits right behind another token. */
    @Test fun aSecondSecretBehindATokenStaysHidden() {
        val value = "hunter" + "2"
        for (named in listOf("--token $value", "password: $value", "--password \"${"long"}password is $value\"")) {
            val body = alertOver("Use $madeUp $named now")
            assertHidden(madeUp, body)
            assertFalse(body, body.contains(value))
        }
    }

    /** The question itself is masked too, whole or over rows. */
    @Test fun aTokenInTheQuestionItselfIsMaskedInTheAlert() {
        for (token in listOf(madeUp, "${madeUp.take(18)}\n     ${madeUp.substring(18, 36)}\n     ${madeUp.drop(36)}")) {
            for (over in listOf("Tidy up first.", "$bullet Don't wait.")) {
                val text = shallI(over).replace("Shall I continue?", "Use $token for this push?")
                val body = alertBody(answerable("question", text, "junie"))
                assertHidden(madeUp, body)
                assertTrue(body, body.contains("this push?"))
            }
        }
    }

    /** Tokens of made-up letters, broken anywhere over rows of any width, behind bullets and quotes. */
    @Test fun noBrokenTokenEverShows() {
        val random = java.util.Random(2220)
        val letters = ('A'..'Z') + ('a'..'z') + ('0'..'9')
        fun pick(from: List<String>) = from[random.nextInt(from.size)]
        repeat(400) {
            val token = pick(listOf("gh" + "p_", "gh" + "o_", "github" + "_pat_", "sk" + "-proj-")) +
                (1..36 + random.nextInt(50)).map { letters[random.nextInt(letters.size)] }.joinToString("")
            val before = (0..random.nextInt(4)).joinToString(" ") { pick(listOf(bullet, "Use", "Don't", "the", "\"deploy\"", "'old", "it's", "token:", "$bullet$bullet$bullet", "to")) }
            val width = 8 + random.nextInt(50)
            val head = random.nextInt(width + 1)
            val rows = listOf(token.take(head)).filter { it.isNotEmpty() } + token.drop(head).chunked(width)
            val quote = pick(listOf("", "", "\"", "'"))
            for (shown in listOf(token, rows.joinToString("\n     "))) {
                assertHidden(token, alertOver("$before $quote$shown$quote for this push?"))
            }
        }
    }
}
