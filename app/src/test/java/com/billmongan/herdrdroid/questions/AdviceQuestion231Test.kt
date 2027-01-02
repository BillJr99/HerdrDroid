package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.ui.TextQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdviceQuestion231Test {
    private val pane = Pane("p", "t", "w", "agent", Status.NEEDS_YOU, "", "", tabLabel = "worker", sessionId = "s")
    private val target = pane.copy(id = "p2", tabId = "t2", tabLabel = "lead")
    private val menu = Prompt("Which color?", listOf(Choice("Red", "1", true), Choice("Blue", "2", true)))
    private val prose = TextQuestion("We have time. Should I wait?", "Should I wait?", listOf(TextQuestion.Choice("Yes", "yes")))

    @Test fun onlyKnownPublicSourcesAndNeverTheCoordinator() {
        assertTrue(pane.canShareAdvice(target, false))
        assertFalse(pane.canShareAdvice(target, true))
        assertFalse(pane.canShareAdvice(target, null))
        assertFalse(pane.copy(agent = null, title = "worker").canShareAdvice(target, false))
        assertFalse(pane.copy(tabLabel = "unsafe label").canShareAdvice(target, false))
        assertFalse(target.canShareAdvice(target, false))
        assertFalse(pane.copy(serverTabLabel = "lead").canShareAdvice(target, false))
        assertTrue("a non-private hermes pane shares", pane.copy(agent = "hermes").canShareAdvice(target, false))
        assertFalse(pane.copy(serverTabLabel = "Hermes-Telegram").canShareAdvice(target, false))
    }

    @Test fun noPrivateTextInQuestionOptionOrContext() {
        for (text in listOf("Password?", "Password", "Enter your code", "Verification code1234", "What is the 6 digit code?", "TOTP?", "[redacted]", "•••")) {
            assertTrue(text, adviceForPrompt("a", pane, menu.copy(question = text)).isEmpty())
            assertTrue(text, adviceForPrompt("a", pane, menu.copy(choices = listOf(Choice(text, "1", true)))).isEmpty())
            // 2.3.4: what stands around a harmless question is left out, and the question is still asked.
            val around = adviceForProse("a", pane, prose.copy(message = text + prose.message)).single()
            assertEquals(text, "" to "Should I wait?", around.context to around.question)
        }
        assertTrue("hermes clarify asks", adviceForPrompt("a", pane, menu.copy(hermesClarify = true)).isNotEmpty())
        assertTrue(adviceForPrompt("a", pane, menu.copy(hermesTelegram = true)).isEmpty())
        assertTrue(adviceForPrompt("a", pane, menu.copy(readingQuestion = true)).isEmpty())
    }

    /** OpenCode asks "Permission required" for every command, so the command is part of the question: advice on one never fits the next. */
    @Test fun aPermissionGoesOnlyWithAllThatItAsksFor() {
        val permission = Prompt("Permission required", listOf(Choice("Allow once", "1", true), Choice("Reject", "2", true)),
            openCodePermission = true, approvalIdentity = "ls")
        val q = adviceForPrompt("a", pane, permission).single()
        assertEquals("Permission required\nls", q.question)
        val next = permission.copy(approvalIdentity = "rm -r old")
        assertFalse(q.matches("a", "p", next))
        assertNotEquals(q.digest, adviceForPrompt("a", pane, next).single().digest)
        val cut = adviceForPrompt("a", pane, permission.copy(topOffScreen = true)).single()
        assertTrue("says not complete", "not complete" in cut.question)
        val masked = adviceForPrompt("a", pane, permission.copy(approvalIdentity = "login --password abc")).single()
        assertEquals("Permission required\nlogin --password •••", masked.question)
        val word = adviceForPrompt("a", pane, permission.copy(approvalIdentity = "git push origin main && gh pr create --title \"Freeze _layouts and pin the ical job\"")).single()
        assertTrue("a word alone keeps the command", "pin the ical job" in word.question)
        assertTrue("a hash says nothing", adviceForPrompt("a", pane, permission.copy(approvalIdentity = "a".repeat(64))).isEmpty())
        assertTrue(adviceForPrompt("a", pane, permission.copy(openCodePermission = false, approvalIdentity = null)).isEmpty())
    }

    @Test fun matchesOnlyThisServerPaneAndQuestionAndIgnoresHighlight() {
        val q = adviceForPrompt("a", pane, menu).single()
        assertTrue(q.id.matches(Regex("[0-9a-f]{32}")))
        assertTrue(q.digest.matches(Regex("[0-9a-f]{64}")))
        assertEquals(q.id, adviceForPrompt("a", pane, menu.copy(selected = "1")).single().id)
        assertTrue(q.matches("a", "p", menu.copy(selected = "2")))
        assertFalse(q.matches("b", "p", menu))
        assertFalse(q.matches("a", "p2", menu))
        val changed = menu.copy(choices = menu.choices.reversed())
        assertFalse(q.matches("a", "p", changed))
        assertNotEquals(q.digest, adviceForPrompt("a", pane, changed).single().digest)
        assertNotEquals(q.id, adviceForPrompt("a", pane.copy(sessionId = "new"), menu).single().id)
    }

    @Test fun proseUsesTheEndOfTheMessageAndRejectsOtherMessages() {
        val text = prose.copy(message = "Earlier." + " ".repeat(1500) + prose.message)
        val q = adviceForProse("a", pane, text).single()
        assertTrue(q.matches("a", "p", text))
        assertFalse(q.matches("a", "p", prose))
        assertFalse(q.matches("a", "p", menu))
        assertFalse("Earlier" in q.context)
        assertTrue("We have time" in q.context)
        assertEquals(listOf("Yes"), q.options)
    }

    @Test fun toolsIncludeEachStepAndOnlyTheCurrentStepMatchesTheCard() {
        val input = """{"questions":[{"question":"Which color?","options":[{"label":"Red"},{"label":"Blue"}]},
            {"question":"Which shape?","options":[{"label":"Square"},{"label":"Circle"}]}]}"""
        for (name in listOf("AskUserQuestion", "ask", "question")) {
            val tool = ToolItem("k", "call", name, "", "", input, null, null, null, ToolState.RUNNING)
            val qs = adviceForPrompt("a", pane, menu, listOf(TextItem("m", "Choose a theme."), tool))
            assertEquals(listOf("Which color?", "Which shape?"), qs.map { it.question })
            val other = menu.copy(choices = menu.choices.reversed())
            assertEquals(other.choices.map { it.label }, adviceForPrompt("a", pane, other, listOf(tool)).single().options)
            assertNotEquals(qs[0].id, qs[1].id)
            assertEquals(listOf("Square", "Circle"), qs[1].options)
            assertTrue("Choose a theme" in qs[0].context)
            assertTrue(qs[0].matches("a", "p", menu))
            assertFalse(qs[1].matches("a", "p", menu))
        }
    }

    @Test fun askDoesNotCopyChoicesFromAnotherStep() {
        val ask = OmpAsk.State(listOf("1. Which color?", "2. Which shape?"), 0, 2, false, openAt = 0)
        val qs = adviceForPrompt("a", pane, menu.copy(ompAsk = ask))
        assertEquals(2, qs.size)
        assertEquals(listOf("Red", "Blue"), qs.first().options)
        assertTrue(qs.last().options.isEmpty())
    }

    @Test fun sharedCommandMaskingTable() {
        val file = listOf(java.io.File("../plugins/advice/tests/masking-commands.json"),
            java.io.File("plugins/advice/tests/masking-commands.json")).first { it.exists() }
        val table = org.json.JSONObject(file.readText())
        fun item(command: String) = AskItem("1", "a".repeat(64), 0, 0, "p", "t", "a", "", "/w", command, false, "", "", Undo.UNKNOWN)
        val whole = table.getJSONArray("whole")
        for (i in 0 until whole.length()) {
            val command = whole.getString(i)
            val shown = shareableCommand(item(command))
            assertFalse("a word alone hid: $command", shown.masked)
            assertEquals(command, shown.command)
        }
        val hide = table.getJSONArray("hide")
        for (i in 0 until hide.length()) {
            val row = hide.getJSONObject(i)
            val command = row.getString("command")
            val shown = shareableCommand(item(command))
            assertTrue("secret value not masked: $command", shown.masked)
            assertFalse("secret leaked: $command", row.getString("value") in shown.command)
            assertTrue("rest of command missing: $command", row.getString("keep") in shown.command)
        }
    }
}
