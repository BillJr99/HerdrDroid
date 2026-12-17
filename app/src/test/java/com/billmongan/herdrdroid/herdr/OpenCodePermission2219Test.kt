package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (Bill: "Opencode permission didn't render in chat view please fix in 2.2.19"): a real OpenCode 2.5.1
 * "△ Permission required" dialog, read from a pane with `herdr pane read --source recent --format ansi`
 * (user name replaced). The buttons and the "ctrl+f fullscreen ⇆ select enter confirm" hints share one row,
 * and a gutter-only row closes the dialog at the bottom of the screen.
 */
class OpenCodePermission2219Test {
    private fun screen(n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2219/opencode/$n.ansi")) { n }.readText()

    private fun card(n: String) =
        checkNotNull(detectPrompt(screen(n), blocked = true, agent = "opencode")) { "$n did not parse" }.forCard()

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
}
