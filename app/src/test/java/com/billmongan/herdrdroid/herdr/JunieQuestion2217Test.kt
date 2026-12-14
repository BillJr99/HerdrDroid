package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Junie 26.12.1's own ask_user question (card hd2217-junie-questions). Real capture:
 * outputs/hd2217/junie/fixture-question-single.txt, copied to captures/hd2217-junie.
 *
 * The question matches no other parser, so before this it showed as plain screen text with no card
 * and no blocked status. It is now a real card: the options answer with arrows and Enter, and the
 * "Or type your own answer" row is the one typed row. "Chat about this" is not offered.
 */
class JunieQuestion2217Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2217-junie/$name")).readText()
    private val question = res("fixture-question-single.txt")

    private fun statusOf(status: String) = when (status) {
        "blocked" -> Status.NEEDS_YOU
        "working" -> Status.WORKING
        "done" -> Status.DONE
        "idle" -> Status.IDLE
        else -> Status.UNKNOWN
    }

    private fun pane(status: String = "unknown") =
        Pane("w2:pQuestion", "w2:t1", "w2", "junie", statusOf(status), "junie", "/home/user/work/junie",
            tabLabel = "junie", sessionId = null, terminalId = "t1")

    @Test fun questionIsARealCardWithOptionsAndTheTypeOwnRow() {
        val p = detectPrompt(question, blocked = true, agent = "junie")
        assertNotNull(p)
        assertEquals("Which color do you prefer?", p!!.question)
        assertEquals(
            listOf("Red (recommended)", "Green", "Blue", "Or type your own answer…"),
            p.choices.map { it.label },
        )
        assertEquals(
            listOf("A bold, warm choice.", "A fresh, natural choice.", "A cool, calming choice.", null),
            p.choices.map { it.description },
        )
        assertEquals("1", p.selected)
        assertFalse("Chat about this is not offered", p.choices.any { it.label.equals("Chat about this", true) })
    }

    @Test fun optionsAnswerWithArrowsAndEnter() {
        val p = detectPrompt(question, blocked = true, agent = "junie")!!
        assertEquals(listOf("enter"), menuKeys(p, p.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices[1]))
        assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choices[2]))
        val fromBlue = p.copy(selected = "3")
        assertEquals(listOf("up", "up", "enter"), menuKeys(fromBlue, fromBlue.choices[0]))
        // The type-own row is typed, never a digit: move there, then the text goes through the typed path.
        val own = p.choices[3]
        assertTrue(isTypedAnswerChoice(own.label))
        assertEquals(listOf("down", "down", "down"), moveKeys(p, own))
        for (c in p.choices.take(3)) {
            assertFalse("not a typed row: ${c.label}", isTypedAnswerChoice(c.label))
            assertNotNull(menuKeys(p, c))
        }
    }

    @Test fun questionBeatsHerdrWorkingOrIdle() {
        for (status in listOf("working", "idle", "done")) {
            val pane = pane(status)
            assertEquals("herdr $status", Status.NEEDS_YOU, markScreenNeedsYou(listOf(pane), mapOf(pane.id to question)).single().status)
        }
        // Gone from the screen: herdr's status stands again.
        val idle = res("fixture-idle.txt")
        val pane = pane("working")
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(pane), mapOf(pane.id to idle)).single().status)
    }

    @Test fun noQuestionOnTheIdleScreen() {
        assertNull(detectPrompt(res("fixture-idle.txt"), blocked = true, agent = "junie"))
    }
}
