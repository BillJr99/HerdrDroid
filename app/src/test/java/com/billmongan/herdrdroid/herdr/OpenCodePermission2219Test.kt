package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user: "Opencode permission didn't render in chat view please fix in 2.2.19"): a real OpenCode 2.5.1
 * "△ Permission required" dialog, read from a pane with `herdr pane read --source recent --format ansi`
 * (user name replaced). The buttons and the "ctrl+f fullscreen ⇆ select enter confirm" hints share one row,
 * and a gutter-only row closes the dialog at the bottom of the screen.
 */
class OpenCodePermission2219Test {
    /** Wide (no sidebar), an edit with its diff, a command wrapped over three rows, and a 130-column pane with the sidebar. */
    private val ALL = listOf("251-permission-wide", "251-permission-edit", "251-permission-wrapped", "251-permission-sidebar",
        "251-permission-sidebar-long", "251-permission-bgshell", "251-permission-chain", "251-permission-subagent",
        "251-permission-mount")

    private fun screen(n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2219/opencode/$n.ansi")) { n }.readText()

    private fun card(n: String, text: String = screen(n), blocked: Boolean = true) =
        checkNotNull(detectPrompt(text, blocked = blocked, agent = "opencode")) { "$n did not parse" }.forCard()

    private fun assertAnswerable(n: String, p: Prompt) {
        assertFalse(n, p.terminalReview)
        assertTrue(n, p.openCodePermission)
        assertEquals(n, listOf("Allow once", "Always allow", "Reject"), p.choices.map { it.label })
    }

    @Test fun openCode251PermissionMakesAnAnswerableCard() {
        val p = card("251-permission-wide")
        assertFalse(p.terminalReview)
        assertTrue(p.openCodePermission)
        assertEquals("Permission required", p.question.lines().first())
        assertEquals(listOf("Allow once", "Always allow", "Reject"), p.choices.map { it.label })
        assertEquals("1", p.selected)
    }

    @Test fun openCode251PermissionShowsTheCommand() {
        val p = card("251-permission-wide")
        assertTrue(p.question + p.parts, (p.question + p.parts).contains("git clean -f -n"))
    }

    @Test fun openCode251PermissionAnswersSendTheDialogKeys() {
        val p = card("251-permission-wide")
        assertEquals(listOf("enter"), menuKeys(p, p.choices.single { it.label == "Allow once" }))
        assertEquals(listOf("right", "enter"), menuKeys(p, p.choices.single { it.label == "Always allow" }))
        assertEquals(listOf("esc"), menuKeys(p, p.choices.single { it.label == "Reject" }))
    }

    @Test fun openCode251PermissionIsFoundWhileHerdrSaysWorking() {
        assertNotNull(detectPrompt(screen("251-permission-wide"), blocked = false, agent = "opencode"))
    }

    // herdr 0.9.5 ends each styled row with CR LF, as the app's own styled viewport read gets it.
    @Test fun openCode251PermissionReadsWithCarriageReturns() {
        for (n in ALL) {
            val p = card(n, screen(n).replace("\n", "\r\n"))
            assertAnswerable(n, p)
            assertEquals(n, "1", p.selected)
        }
    }

    // The plain read (no styles) still makes the card; only the highlight is unknown.
    @Test fun openCode251PermissionReadsFromThePlainScreen() {
        for (n in ALL)
            assertAnswerable(n, card(n, stripAnsi(screen(n))))
    }

    @Test fun openCode251EditPermissionShowsTheFileAndAnswers() {
        val p = card("251-permission-edit")
        assertAnswerable("edit", p)
        assertEquals("1", p.selected)
        assertTrue(p.question + p.parts, (p.question + p.parts).contains("Edit hello.txt"))
        assertEquals(listOf("esc"), menuKeys(p, p.choices.single { it.label == "Reject" }))
    }

    @Test fun openCode251WrappedCommandPermissionShowsTheWholeCommand() {
        val p = card("251-permission-wrapped")
        assertAnswerable("wrapped", p)
        assertEquals("1", p.selected)
        val shown = p.question + p.parts
        assertTrue(shown, shown.contains("dry-run-listing-finished-for-the-permission-capture"))
    }

    @Test fun openCode251PermissionPromotesThePaneWhileHerdrSaysWorking() {
        for (n in ALL)
            assertNotNull(n, openCodeNeedsYouReason(screen(n)))
    }

    // A 130-column pane: OpenCode draws its sidebar, and the sidebar's path row sits in the dialog's
    // gutter under the buttons, right of the hints.
    @Test fun openCode251SidebarPermissionMakesAnAnswerableCard() {
        val p = card("251-permission-sidebar")
        assertAnswerable("sidebar", p)
        assertEquals("1", p.selected)
        val shown = p.question + p.parts
        assertTrue(shown, shown.contains("demo-m11-report/ 2>/dev/null"))
        assertFalse(shown, shown.contains("sample-project-demo1:main"))
    }

    // The Chat view's other reads of the same screen: none of them may take the card's place.
    @Test fun openCode251PermissionIsNotADraftAnErrorOrAStaleBlock() {
        for (n in ALL) {
            val raw = screen(n)
            val plain = stripAnsi(raw)
            assertNull(n, paneDraftOf(plain, "opencode"))
            assertNull(n, paneDraftOf(raw, "opencode"))
            assertFalse(n, isStuckComposerDraft(plain, "opencode"))
            assertTrue(n, hasRealDialogSignal(raw, "opencode"))
            assertNull(n, agentErrorNotice(raw, "opencode", "OpenCode"))
            assertFalse(n, openCodeStaleBlocked(raw))
            assertFalse(n, openCodeBackgroundDrawer("opencode", plain))
            val p = card(n)
            assertEquals(n, p, withNeedsYouCard(Status.NEEDS_YOU, p, suppressed = false, agent = "OpenCode",
                visibleScreen = raw, agentId = "opencode"))
        }
    }

    // Four command rows beside the sidebar: joined for display, every part of the command shown.
    @Test fun openCode251SidebarLongCommandShowsAllOfIt() {
        val p = card("251-permission-sidebar-long")
        assertAnswerable("sidebar-long", p)
        val shown = p.question + p.parts
        assertTrue(shown, shown.contains("git diff --stat"))
        assertTrue(shown, shown.contains("m11s2.diff"))
        assertFalse(shown, shown.contains("sample-project-demo1:main"))
    }

    // The user, 2026-12-17: "Also test the 3 guesses" and "try to simulate the types of permissions we're having trouble
    // rendering like opencode command approvals". Real OpenCode 2.5.1 dialogs raised by a policy-checker plugin
    // (a plugin that turns a shell call into an ask), as a stock OpenCode pane with that plugin runs it.

    // A background shell (sleep 900) still running while the next command asks.
    @Test fun openCode251PermissionBesideABackgroundShell() {
        val p = card("251-permission-bgshell")
        assertAnswerable("bgshell", p)
        assertTrue(p.question + p.parts, (p.question + p.parts).contains("git clean -f -n"))
        assertEquals(listOf("enter"), menuKeys(p, p.choices[0]))
        assertEquals(listOf("esc"), menuKeys(p, p.choices[2]))
    }

    // A long multi-line "cd X && git status ... && ls ..." chain: six command rows, all of it shown.
    @Test fun openCode251PermissionForALongChain() {
        val p = card("251-permission-chain")
        assertAnswerable("chain", p)
        val shown = (p.question + p.parts).replace(Regex("""\s+"""), " ")
        for (part in listOf("git status", "git log --oneline -3", "git diff --stat HEAD", "git clean -f -n", "chain-finished-for-the-permission-capture"))
            assertTrue("$part in $shown", shown.contains(part))
    }

    // A subagent's (task tool) command: its dialog shows in the main session view, with the subagent running.
    @Test fun openCode251SubagentPermission() {
        val p = card("251-permission-subagent")
        assertAnswerable("subagent", p)
        assertTrue(p.question + p.parts, (p.question + p.parts).contains("date +%s%N"))
        assertNotNull(detectPrompt(screen("251-permission-subagent"), blocked = false, agent = "opencode"))
    }

    // A live ask from a lane's pane: "git rm" chained before a container run with a bind mount, five command rows.
    @Test fun openCode251PermissionForAMountedContainerRun() {
        val p = card("251-permission-mount")
        assertAnswerable("mount", p)
        val shown = (p.question + p.parts).replace(Regex("""\s+"""), " ")
        for (part in listOf("git rm -q", "docker run --rm", "cargo test -p sample-sim1 --test keymap"))
            assertTrue("$part in $shown", shown.contains(part))
        assertEquals(listOf("esc"), menuKeys(p, p.choices[2]))
    }
}
