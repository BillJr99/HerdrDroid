package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * A card that changes or moves while a finger is on it or near it. The finger stays on one place of the screen, as a
 * person's does, so a button that moves away or turns into another one is seen. Chat from the agent's log ("log") and
 * chat read from its screen ("screen") scroll in different ways, so both run.
 */
@RunWith(Parameterized::class)
internal class MovingCardAcceptanceTest(private val card: String, private val view: String) {
    @get:Rule val rule = createEmptyComposeRule()

    private val labels = if (card == "question") listOf("Green", "Blue", "Red") else listOf("Yes", "No")
    private val menu get() = AGENT_CASES.single { it.agent == "claude" }
        .let { if (card == "question") it.question else it.approval }!!.menu()
    private val first = asset(if (card == "question") "claude-2214-composer/question.txt" else "claude/sim/approval.ansi")
    /** The agent's next dialog: the same shape with another subject. */
    private val second = if (card == "question") listOf("Red" to "Cat", "red" to "cat", "Green" to "Mouse", "green" to "mouse",
        "Blue" to "Bird", "blue" to "bird", "color" to "animal", "Color" to "Animal").fold(first) { s, (a, b) -> s.replace(a, b) }
        else first.replace("sample.txt", "plan-b.txt")
    private val secondMark = if (card == "question") "Which animal" else "plan-b.txt"
    private val picked = mutableListOf<String>()

    private fun host() = RecordingHost("claude", first, "blocked").also { h ->
        val menu = menu
        h.react = { entry -> menu.press(entry)?.let { picked += it; h.screen = asset("claude/sim/idle.ansi"); h.status = "idle" } }
        if (view == "log") h.log = List(14) { "Reply $it of the sample conversation." }
    }
    private fun newRow(h: RecordingHost) {
        h.log?.let { h.log = it + "A new reply that arrives while the card is open, long enough to take two lines on a phone." }
            ?: run { h.screen = h.screen.replaceFirst("────", "● A new reply that arrives while the card is open.\n\n────") }
    }
    private fun note(text: String) = println("MOVING [$card $view] $text")
    private fun open(test: (OpenApp, RecordingHost) -> Unit) {
        val h = host()
        OpenApp(rule, h).use { app ->
            app.untilShown("the card") { app.placeOf(labels) }
            if (view == "log") app.until("the conversation") { app.vm.transcriptItems.isNotEmpty() }
            app.settle(2_000)
            test(app, h)
        }
    }

    /** Off the bottom by a finger, so the chat no longer follows its latest row. */
    private fun scrollUpALittle(app: OpenApp) {
        val (_, at) = app.placeOf(labels)
        app.dragDown(Offset(at.x, at.y), 70 * InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density)
        app.settle(2_000)
    }

    /** The agent's dialog is replaced while the finger is down: the new dialog was never under the finger. */
    @Test fun aPressStartedOnOneDialogNeverAnswersTheNext() = open { app, h ->
        val (label, at) = app.placeOf(labels)
        val pressed = app.under(at)
        app.fingerDown(at)
        h.screen = second
        val seen = mutableListOf<String?>(pressed)
        repeat(90) { app.tick(); app.under(at).let { if (it != seen.last()) seen += it } }
        note("swap: under the finger over time $seen notice ${app.vm.notice}")
        val now = app.under(at)
        app.fingerUp()
        app.settle()
        val held = h.received.toList()
        note("swap: down on <$pressed> ($label), up on <$now>, sent $held refused ${h.refused.size} notice ${app.vm.notice}")
        val again = app.placeOf(listOf("Mouse", "Bird", "Cat").takeIf { card == "question" } ?: labels)
        app.fingerDown(again.second); app.fingerUp()
        app.settle()
        note("swap control: a fresh tap on ${again.first} sent ${h.received.drop(held.size)} refused ${h.refused.size} notice ${app.vm.notice}")
        assertEquals("down on <$pressed>, up on <$now>", emptyList<String>(), held)
        assertTrue("the control tap sent nothing", h.received.size > held.size)
    }

    /** A new row moves the card under a finger that is down: the pressed option is sent, or nothing. */
    @Test fun aPressOnAMovingCardSendsThePressedOptionOrNothing() = open { app, h ->
        scrollUpALittle(app)
        val (label, at) = app.placeOf(labels)
        val pressed = app.under(at)
        val tops = mutableListOf(app.topOf(label))
        app.fingerDown(at)
        newRow(h)
        repeat(60) { app.tick(); tops += app.topOf(label) }
        val now = app.under(at)
        app.fingerUp()
        app.settle()
        note("shift: tops ${tops.distinct()} down on <$pressed>, up on <$now>, sent ${h.received} picked $picked")
        assertTrue("down on <$pressed>, up on <$now>, picked $picked", picked.isEmpty() && h.received.isEmpty() || picked == listOf(label))
    }

    /** A person aims at an option, the card is replaced, and the finger lands at once. */
    @Test fun aTapAimedBeforeTheDialogChangedIsNotSent() = open { app, h ->
        val (label, at) = app.placeOf(labels)
        val aimed = app.under(at)
        h.screen = second
        app.untilShown("the next dialog") { assertTrue(app.has(secondMark)) }
        val hit = app.under(at)
        app.fingerDown(at); app.fingerUp()
        app.settle()
        note("aim: aimed at <$aimed> ($label), landed on <$hit>, sent ${h.received} picked $picked")
        assertEquals("aimed at <$aimed>, landed on <$hit>", emptyList<String>(), h.received.toList())
    }

    /** A person aims at an option, a new row moves the card, and the finger lands at once. */
    @Test fun aTapAimedBeforeTheCardMovedIsNotSent() = open { app, h ->
        scrollUpALittle(app)
        val (label, at) = app.placeOf(labels)
        val aimed = app.under(at)
        val top = app.topOf(label)
        newRow(h)
        for (i in 0 until 60) { app.tick(); if (app.topOf(label) != top) break }
        val hit = app.under(at)
        app.fingerDown(at); app.fingerUp()
        app.settle()
        note("aim-shift: aimed at <$aimed> ($label) top $top then ${app.topOf(label)}, landed on <$hit>, sent ${h.received} picked $picked")
        assertTrue("aimed at <$aimed>, landed on <$hit>, picked $picked", picked.isEmpty() && h.received.isEmpty() || picked == listOf(label))
    }

    /** The banner over the chat goes away by itself: an option a person scrolled to stays where it is. */
    @Test fun aBannerThatGoesAwayDoesNotMoveTheCard() = open { app, h ->
        app.send("Report this when you are done")
        app.settle(1_500)
        scrollUpALittle(app)
        val (label, at) = app.placeOf(labels)
        val aimed = app.under(at)
        val top = app.topOf(label)!!
        val log = mutableListOf("$top notice=${app.vm.notice}")
        var moved = false
        for (i in 0 until 250) {
            app.tick()
            val line = "${app.topOf(label)} notice=${app.vm.notice}"
            if (line != log.last()) log += line
            if (app.topOf(label)?.let { abs(it - top) >= 8 } != false) { moved = true; break }
        }
        val hit = app.under(at)
        app.fingerDown(at); app.fingerUp()
        app.settle()
        note("banner: aimed at <$aimed> ($label), $log, landed on <$hit>, sent ${h.received} picked $picked")
        assertTrue("$label moved: $log, landed on <$hit>, sent ${h.received}", !moved)
    }

    /** Scrolled up by finger to read the card: a new row leaves every option where it is. */
    @Test fun aNewRowDoesNotMoveACardReachedByFinger() = open { app, h ->
        val before0 = labels.map { it to app.topOf(it) }
        scrollUpALittle(app)
        val (label, _) = app.placeOf(labels)
        val before = app.topOf(label)!!
        val tops = mutableListOf<Float?>(before)
        newRow(h)
        repeat(80) { app.tick(); tops += app.topOf(label) }
        note("drag: opened at $before0, after the drag $label at $before, then ${tops.distinct()} sent ${h.received}")
        val after = app.topOf(label)
        assertTrue("$label moved from $before to $after", after != null && abs(after - before) < 8)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} {1}")
        fun cases() = listOf("question", "approval").flatMap { c -> listOf("log", "screen").map { arrayOf(c, it) } }
    }
}
