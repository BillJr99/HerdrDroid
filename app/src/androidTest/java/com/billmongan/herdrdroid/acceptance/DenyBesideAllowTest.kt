package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Grok's approval has "No, reject" right under "Yes, proceed": a card that moves as a person taps No must not allow. */
internal class DenyBesideAllowTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun run(log: Boolean) {
        val case = AGENT_CASES.single { it.agent == "grok" }
        val dialog = case.approval!!
        val host = RecordingHost("grok", asset(dialog.asset), "blocked")
        val menu = dialog.menu()
        val picked = mutableListOf<String>()
        host.react = { e -> if (picked.isEmpty()) menu.press(e)?.let { picked += it; host.screen = asset(case.idle); host.status = "idle" } }
        if (log) host.log = List(14) { "Reply $it of the sample conversation." }
        OpenApp(rule, host).use { app ->
            app.untilShown("the card") { checkNotNull(app.topOf(dialog.deny)) }
            if (log) app.until("the conversation") { app.vm.transcriptItems.isNotEmpty() }
            app.settle(2_000)
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            // By finger, until No is wholly on the screen and the chat is off its bottom.
            val middle = app.placeOf(listOf("Yes, and don't ask", "Never allow", dialog.deny)).second
            repeat(12) { i -> if (i == 0 || runCatching { app.placeOf(listOf(dialog.deny)) }.isFailure) { app.dragDown(Offset(middle.x, middle.y), 60 * density); app.settle(1_000) } }
            val (_, at) = app.placeOf(listOf(dialog.deny))
            val aimed = app.under(at); val top = app.topOf(dialog.deny)
            if (log) host.log = host.log!! + "A new reply that arrives while the card is open."
            else host.screen = host.screen.replaceFirst("\n", "\n● A new reply that arrives while the card is open.\n\n")
            for (i in 0 until 60) { app.tick(); if (app.topOf(dialog.deny) != top) break }
            val hit = app.under(at)
            app.fingerDown(at); app.fingerUp()
            app.settle()
            println("MOVING [grok deny log=$log] aimed at <$aimed> top $top then ${app.topOf(dialog.deny)}, landed on <$hit>, sent ${host.received} picked $picked")
            assertTrue("aimed at <$aimed>, landed on <$hit>, picked $picked", picked.isEmpty() || picked == listOf(dialog.deny))
        }
    }
    @Test fun inTheLogsChat() = run(true)
    @Test fun inTheScreensChat() = run(false)
}
