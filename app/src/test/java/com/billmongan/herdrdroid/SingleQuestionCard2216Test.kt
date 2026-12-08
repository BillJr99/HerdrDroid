package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class SingleQuestionCard2216Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun passage2Screen(
        chipLine: String = "\u001B[0m \u001B[38;2;0;0;0m\u001B[48;2;177;185;249m ☐ Passage 2 \u001B[0m",
        blankAfterTopRule: Boolean = false,
        typedLabel: String = "Type something…",
        includeDivider: Boolean = true,
        chatLine: String? = "  4. Chat about this",
        descIndent: Int = 5,
        footerExtra: String = "",
        bottomClipped: String? = null,
    ): String = buildList {
        val rule = "─".repeat(96)
        val descPad = " ".repeat(descIndent)
        add(rule)
        if (blankAfterTopRule) add("")
        add(chipLine)
        add("")
        add("Which translation note should the second reader keep at the end of Passage 2")
        add("before checking the remaining annotations?")
        add("")
        add("❯ 1. Keep literal gloss")
        add("${descPad}Preserves word order from the source clause for direct side-by-side comparison.")
        add("  2. Smooth English phrasing")
        add("${descPad}Rewrites the clause into idiomatic English and moves the source note below.")
        add("  3. $typedLabel")
        if (includeDivider) add(rule)
        if (chatLine != null) add(chatLine)
        if (bottomClipped != null) add(" $bottomClipped")
        add("")
        add("Enter to select · ↑/↓ to navigate · Esc to cancel$footerExtra")
    }.joinToString("\n")

    @Test fun singleQuestionPassage2WithEllipsisAndTypeSomethingElseOrOtherIsAnswerableCard() {
        for (typedLabel in listOf("Type something…", "Type something else", "Other")) {
            val raw = passage2Screen(typedLabel = typedLabel)
            val prompt = checkNotNull(detectPrompt(raw, blocked = true, agent = "claude")) {
                "null prompt for typed label $typedLabel"
            }
            assertFalse("single-question Ask ($typedLabel) must not fall back to terminal review", prompt.terminalReview)
            assertTrue("expected claudeAsk for $typedLabel", prompt.claudeAsk)
            assertEquals("Passage 2", prompt.shownParts().tabs.single().title)
            assertTrue(prompt.question.contains("second reader keep at the end of Passage 2"))
            assertTrue(prompt.question.contains("remaining annotations?"))
            val visibleChoices = shownChoices(prompt.choices)
            assertEquals(3, visibleChoices.size)
            assertEquals("Keep literal gloss", visibleChoices[0].label)
            assertEquals(
                "Preserves word order from the source clause for direct side-by-side comparison.",
                visibleChoices[0].description,
            )
            assertEquals("Smooth English phrasing", visibleChoices[1].label)
            assertEquals(
                "Rewrites the clause into idiomatic English and moves the source note below.",
                visibleChoices[1].description,
            )
            assertTrue("typed choice must be recognized: ${visibleChoices[2].label}", isTypedAnswerChoice(visibleChoices[2].label))
        }
    }

    @Test fun singleQuestionPassage2ChipVariantsWithoutBoxAndFourSpaceDescAndExtraFooterAreAnswerable() {
        val variants = listOf(
            passage2Screen(chipLine = "\u001B[0m \u001B[38;2;0;0;0m\u001B[48;2;177;185;249m Passage 2 \u001B[0m"),
            passage2Screen(chipLine = " [Passage 2]", blankAfterTopRule = true, typedLabel = "Type something.", descIndent = 4, footerExtra = " · Tab to amend"),
        )
        for ((idx, raw) in variants.withIndex()) {
            val prompt = checkNotNull(detectPrompt(raw, blocked = true, agent = "claude")) { "variant $idx returned null" }
            assertFalse("variant $idx fell back to terminalReview", prompt.terminalReview)
            assertTrue("variant $idx should mark claudeAsk", prompt.claudeAsk)
            assertEquals("Passage 2", prompt.shownParts().tabs.single().title)
            assertEquals("Keep literal gloss", prompt.choices[0].label)
            assertNotNull(prompt.choices[0].description)
            assertEquals("Smooth English phrasing", prompt.choices[1].label)
            assertNotNull(prompt.choices[1].description)
            assertTrue(prompt.choices.any { isTypedAnswerChoice(it.label) })
        }
    }

    @Test fun singleQuestionPassage2WithUnnumberedChatOrWithoutChatDividerIsAnswerableAndClippedBottomStaysReview() {
        val unnumberedChat = passage2Screen(typedLabel = "Type something…", includeDivider = true, chatLine = "  Chat about this")
        val noChatAtAll = passage2Screen(typedLabel = "Type something…", includeDivider = false, chatLine = null)
        val noChatOther = passage2Screen(typedLabel = "Other", includeDivider = false, chatLine = null)

        for ((name, raw) in listOf("unnumberedChat" to unnumberedChat, "noChatAtAll" to noChatAtAll, "noChatOther" to noChatOther)) {
            val prompt = checkNotNull(detectPrompt(raw, blocked = true, agent = "claude")) { "$name returned null" }
            assertFalse("$name must not fall back to terminalReview", prompt.terminalReview)
            assertTrue("$name must be claudeAsk", prompt.claudeAsk)
            assertEquals("Passage 2", prompt.shownParts().tabs.single().title)
            assertEquals("Keep literal gloss", prompt.choices[0].label)
            assertEquals("Smooth English phrasing", prompt.choices[1].label)
            assertTrue(prompt.choices.any { isTypedAnswerChoice(it.label) })
        }

        // Negative guard: when bottom is clipped ("↓ 2 more lines") and no Chat divider is shown, stay non-actionable review.
        val clippedBottom = passage2Screen(
            typedLabel = "Type something…",
            includeDivider = false,
            chatLine = null,
            bottomClipped = "↓ 2 more lines",
        )
        val clippedPrompt = detectPrompt(clippedBottom, blocked = true, agent = "claude")
        assertTrue(
            "bottom-clipped Ask must not become actionable",
            clippedPrompt == null || clippedPrompt.terminalReview,
        )
    }

    @Test fun singleQuestionPassage2IsAnswerableInBothChatAndQuestionsView() = fixture {
        val raw = passage2Screen(
            chipLine = "\u001B[0m \u001B[38;2;0;0;0m\u001B[48;2;177;185;249m Passage 2 \u001B[0m",
            typedLabel = "Type something…",
            chatLine = "  4. Chat about this",
        )
        frame = raw
        recent = raw
        onSendKeys = {
            if (sent.lastOrNull() == "down enter") {
                val doneScreen = listOf(
                    "● Answered Claude's questions:",
                    "  ⎿  · Which translation note should the second reader keep at the end of Passage 2 before checking the remaining annotations? → Smooth English phrasing",
                    "",
                    "❯ ",
                ).joinToString("\n")
                frame = doneScreen
                recent = doneScreen
            }
        }

        // 1. Questions view
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, entry.state)
        val qCard = checkNotNull(entry.prompt)
        assertFalse("Questions view card must not require terminalReview", qCard.terminalReview)
        assertEquals("Passage 2", qCard.shownParts().tabs.single().title)
        assertEquals("Smooth English phrasing", qCard.choices[1].label)
        assertNotNull(entry.target)

        // 2. Chat view
        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val chatCard = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse("Chat view card must not fall back to terminalReview", chatCard.terminalReview)
        assertTrue(chatCard.claudeAsk)
        assertEquals("Passage 2", chatCard.shownParts().tabs.single().title)
        assertEquals("Keep literal gloss", chatCard.choices[0].label)
        assertEquals(
            "Preserves word order from the source clause for direct side-by-side comparison.",
            chatCard.choices[0].description,
        )
        assertEquals("Smooth English phrasing", chatCard.choices[1].label)

        var feedback: String? = null
        vm.answerChoice("p1", chatCard, chatCard.choices[1], feedback = { feedback = it })
        settle()
        assertEquals(listOf("down enter"), sent)
        assertNull("answering option 2 must succeed cleanly: $feedback", feedback)
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-sq", name = "FixtureSQ", host = "127.0.0.1", port = 1, user = "fixsq", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var frame: String = "Idle"
        var recent: String? = null
        var onSendKeys: (() -> Unit)? = null
        val sent = mutableListOf<String>()

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = 0, terminalId = "t1")))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
            """.trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                val occupantNow = cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !cardGuardScreenMatches(frame, m.groupValues[2], "claude")) {
                    return ExecResult(CARD_CHANGED_EXIT, CARD_REFUSED_MARK + "\n", "")
                }
                var out = ""
                var last = ok("")
                for (part in m.groupValues[3].split(" && ")) {
                    last = if (part.startsWith("echo ")) ok(part.removePrefix("echo ") + "\n") else immediate(part, timeoutSeconds, expectedConnection)
                    out += last.out
                    if (last.exit != 0) break
                }
                return last.copy(out = out)
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$pane}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(recent ?: frame)
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    sent += command.substringAfter("'p1' ").replace("'", "")
                    onSendKeys?.invoke()
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }
}
