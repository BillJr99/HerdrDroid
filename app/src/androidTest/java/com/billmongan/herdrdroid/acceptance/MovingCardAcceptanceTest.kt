package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Release acceptance row 8: a card that moves or changes while a person answers it never sends an option the person
 * did not aim at. The finger stays on one place of the screen, as a person's does. The chat from the agent's log
 * ("log") and the chat read from its screen ("screen") scroll in different ways, so both run. In Grok's approval
 * "No, reject" sits right under "Yes, proceed", so there a card that moves down could turn No into Yes.
 */
@RunWith(Parameterized::class)
internal class MovingCardAcceptanceTest(private val card: String, private val view: String) {
    @get:Rule val rule = createEmptyComposeRule()

    private class Shape(val agent: String, val asset: String, val rows: List<String>, val focus: Int, val aims: List<String>,
                        /** What to change for the agent's next dialog of the same shape, and the options to aim at on it. */
                        val next: List<Pair<String, String>>, val mark: String, val nextAims: List<String> = aims)

    private val shape = when (card) {
        "question" -> Shape("claude", "claude-2214-composer/question.txt", listOf("Red", "Green", "Blue", "Other"), 0, listOf("Green", "Blue"),
            listOf("Red" to "Cat", "red" to "cat", "Green" to "Mouse", "green" to "mouse", "Blue" to "Bird", "blue" to "bird",
                "color" to "animal", "Color" to "Animal"), "Which animal", listOf("Mouse", "Bird"))
        "approval" -> Shape("claude", "claude/sim/approval.ansi", listOf("Yes", "Yes, and switch", "No"), 0, listOf("No", "Yes"),
            listOf("sample.txt" to "plan-b.txt"), "plan-b.txt")
        else -> Shape("grok", "grok/sim/approval.ansi", listOf("Always allow", "Yes, proceed", "No, reject", "Never allow", "Yes, and don't ask"), 1,
            listOf("No, reject"), listOf("example.com" to "example.org"), "example.org")
    }
    private val first = asset(shape.asset)
    private val second = shape.next.fold(first) { s, (a, b) -> s.replace(a, b) }
    private val picked = mutableListOf<String>()

    private fun open(test: (OpenApp, RecordingHost) -> Unit) {
        val host = RecordingHost(shape.agent, first, "blocked")
        val menu = Menu(shape.rows, shape.focus, numbers = true)
        host.react = { entry ->
            // A moved card can put another button under the finger, such as Shift+Tab: that is a pick too.
            if (picked.isEmpty() && "prompt:" !in entry) runCatching { menu.press(entry) }.getOrElse { "key $entry" }?.let {
                picked += it
                host.screen = asset("${shape.agent}/sim/idle.ansi"); host.status = "idle"
            }
        }
        if (view == "log") host.log = List(14) { "Reply $it of the sample conversation." }
        OpenApp(rule, host).use { app ->
            app.untilShown("the card") { checkNotNull(shape.aims.firstNotNullOfOrNull { app.topOf(it) }) }
            if (view == "log") app.until("the conversation") { app.vm.transcriptItems.isNotEmpty() }
            app.settle(2_000)
            test(app, host)
        }
    }

    private fun newRow(host: RecordingHost) {
        host.log?.let { host.log = it + "A new reply that arrives while the card is open, long enough to take two lines on a phone." }
            ?: run { host.screen = host.screen.replaceFirst(Regex("────|\\n"), "● A new reply that arrives while the card is open.\n\n$0") }
    }

    private fun aim(app: OpenApp, labels: List<String> = shape.aims): Pair<String, Offset> {
        if (runCatching { app.placeOf(labels) }.isFailure) app.scrollByFingerTo(labels)
        val at = app.placeOf(labels)
        return checkNotNull(app.under(at)) to at
    }
    private fun tapAt(app: OpenApp, at: Offset): String? {
        val hit = app.under(at)
        app.fingerDown(at); app.fingerUp()
        app.settle()
        return hit
    }
    private fun note(text: String) = println("MOVING [$card $view] $text")
    private fun onlyTheAim(aimed: String, what: String) =
        assertTrue(what, picked.isEmpty() || picked.size == 1 && aimed.startsWith(picked[0]))

    /** The agent's dialog is replaced while the finger is down: that press answers neither dialog. */
    @Test fun aPressStartedOnOneDialogDoesNotAnswerTheNext() = open { app, host ->
        val (aimed, at) = aim(app)
        app.fingerDown(at)
        host.screen = second
        app.untilShown("the next dialog") { assertTrue(app.has(shape.mark)) }
        app.settle(2_000)
        val now = app.under(at)
        app.fingerUp()
        app.settle()
        val held = host.received.toList()
        val (fresh, place) = aim(app, shape.nextAims)
        tapAt(app, place)
        note("held, dialog replaced: down on <$aimed>, up on <$now>, sent $held; then a fresh tap on <$fresh> sent ${host.received.drop(held.size)}")
        assertEquals("down on <$aimed>, up on <$now>", emptyList<String>(), held)
        assertTrue("a fresh tap still answers", host.received.size > held.size)
    }

    /** A new row moves the card under a finger that is down: the pressed option is sent, or nothing. */
    @Test fun aPressOnAMovingCardSendsThePressedOptionOrNothing() = open { app, host ->
        app.scrollByFingerTo(shape.aims)
        val (aimed, at) = aim(app)
        app.fingerDown(at)
        newRow(host)
        app.settle(3_000)
        val now = app.under(at)
        app.fingerUp()
        app.settle()
        val what = "held, new row: down on <$aimed>, up on <$now>, sent ${host.received} picked $picked"
        note(what); onlyTheAim(aimed, what)
    }

    /** The dialog is replaced between seeing and tapping: the new one was not read yet, so nothing is sent. */
    @Test fun aTapAimedAtTheLastDialogDoesNotAnswerTheNext() = open { app, host ->
        val (aimed, at) = aim(app)
        host.screen = second
        var gone = false
        for (i in 0 until 150) {
            app.tick()
            val now = app.under(at)
            if (now != aimed) gone = true
            if (gone && now != null && app.has(shape.mark)) break
        }
        val hit = tapAt(app, at)
        val what = "aimed, dialog replaced: aimed at <$aimed>, landed on <$hit>, sent ${host.received}"
        note(what); assertEquals(what, emptyList<String>(), host.received.toList())
    }

    /** A new row moves the card between seeing and tapping: the aimed option is sent, or nothing. */
    @Test fun aTapAimedBeforeTheCardMovedSendsTheAimedOptionOrNothing() = open { app, host ->
        app.scrollByFingerTo(shape.aims)
        val (aimed, at) = aim(app)
        val top = app.topOf(aimed)
        newRow(host)
        for (i in 0 until 60) { app.tick(); if (app.topOf(aimed) != top) break }
        val hit = tapAt(app, at)
        val what = "aimed, new row: aimed at <$aimed>, top was $top, landed on <$hit>, sent ${host.received} picked $picked"
        note(what); onlyTheAim(aimed, what)
    }

    /** A card reached by finger stays where it is when a new row arrives. */
    @Test fun aNewRowDoesNotMoveACardReachedByFinger() = open { app, host ->
        app.scrollByFingerTo(shape.aims)
        staysPut(app, "new row") { newRow(host) }
    }

    /** The banner after a message that waits for the question goes away by itself; the card stays where it is. */
    @Test fun aBannerThatGoesAwayDoesNotMoveTheCard() = open { app, _ ->
        app.send("Report this when you are done")
        app.hideKeyboard()
        app.scrollByFingerTo(shape.aims)
        staysPut(app, "banner") {}
    }

    private fun staysPut(app: OpenApp, why: String, change: () -> Unit) {
        val (aimed, at) = aim(app)
        val top = checkNotNull(app.topOf(aimed))
        fun notices() = listOfNotNull(app.vm.notice, app.vm.sendNoticeFor("p1")).map { it.take(40) }
        val seen = mutableListOf("$top ${notices()}")
        change()
        var moved = false
        for (i in 0 until 250) {
            app.tick()
            "${app.topOf(aimed)} ${notices()}".let { if (it != seen.last()) seen += it }
            moved = app.topOf(aimed)?.let { abs(it - top) >= 8 } ?: true
            if (moved) break
        }
        val hit = tapAt(app, at)
        val what = "stays put, $why: aimed at <$aimed>, tops $seen, a tap there landed on <$hit> and picked $picked"
        note(what); assertTrue(what, !moved)
        assertTrue("a tap on a card that stood still was lost: $what", picked.size == 1 && aimed.startsWith(picked[0]))
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} {1}")
        fun cases() = listOf("question", "approval", "grok approval").flatMap { c -> listOf("log", "screen").map { arrayOf(c, it) } }
    }
}
