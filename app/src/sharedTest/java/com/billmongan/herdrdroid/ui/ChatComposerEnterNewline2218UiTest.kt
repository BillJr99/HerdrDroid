package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.ImeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.idleMainLooperRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.18 (hd2218-enter-newline; Bill, 2026-12-16: "the keyboard turned enter newline into send, I
 * want the keyboard enter to be a line break in 2.2.18"). 2.2.17 (`c391ef672`) gave the composer
 * `ImeAction.Send` with `KeyboardActions(onSend)`, so the soft keyboard's Enter sent the message.
 * The keyboard's Enter must insert a line break in every composer layout (the one-row compact box of
 * the Chat and Terminal views, the full box of Hermes's chat, and the split Steer button while an
 * agent works); only the Send button sends.
 */
@RunWith(AndroidJUnit4::class)
class ChatComposerEnterNewline2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = idleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private class Layout(val name: String, val compact: Boolean, val working: Boolean)

    private val layouts = listOf(
        Layout("chat and terminal (compact)", compact = true, working = false),
        Layout("hermes (full)", compact = false, working = false),
        Layout("working (steer split button)", compact = true, working = true),
    )

    /**
     * One composition (a compose rule takes setContent once per test); each layout is swapped in
     * with a fresh, empty draft, and [test] runs against it.
     */
    private fun eachLayout(start: String = "", test: (Layout, List<String>, () -> String) -> Unit) {
        val sent = mutableListOf<String>()
        var index by mutableStateOf(0)
        var draft by mutableStateOf(start)
        rule.setContent {
            val layout = layouts[index]
            androidx.compose.runtime.key(index) {
                ChatComposer(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = "Message",
                    canSend = draft.isNotBlank(),
                    onSend = { sent += draft },
                    working = layout.working,
                    steerLabel = if (layout.working) "Steer" else null,
                    onQueueWhenIdle = if (layout.working) ({ }) else null,
                    compact = layout.compact,
                )
            }
        }
        for (i in layouts.indices) {
            rule.runOnIdle { sent.clear(); draft = start; index = i }
            rule.waitForIdle()
            test(layouts[i], sent) { draft }
        }
    }

    @Test fun theKeyboardEnterKeyIsALineBreakNotSend() {
        eachLayout(start = "hello") { layout, sent, _ ->
            rule.onNodeWithText("hello").assert(
                SemanticsMatcher("${layout.name}: keyboard action is a line break (ImeAction.Default)") {
                    it.config.getOrElse(SemanticsProperties.ImeAction) { ImeAction.Default } == ImeAction.Default
                },
            )
            // A field with ImeAction.Default has no keyboard action to perform, so the test API refuses
            // it; on the 2.2.17 code this sent the message.
            runCatching { rule.onNodeWithText("hello").performImeAction() }
            rule.waitForIdle()
            assertEquals("${layout.name}: the keyboard Enter sends nothing", emptyList<String>(), sent)
        }
    }

    @Test fun typingANewlineKeepsItInTheDraftAndSendsNothing() {
        eachLayout { layout, sent, draft ->
            rule.onNodeWithText("Message").performTextInput("line one\nline two")
            rule.waitForIdle()
            assertEquals("${layout.name}: the newline stays in the draft", "line one\nline two", draft())
            assertEquals("${layout.name}: nothing sent", emptyList<String>(), sent)
        }
    }

    @Test fun theSendButtonStillSendsTheWholeMultiLineMessage() {
        eachLayout { layout, sent, _ ->
            rule.onNodeWithText("Message").performTextInput("line one\nline two")
            val button = if (layout.working) rule.onNodeWithText("Steer") else rule.onNodeWithContentDescription("Send")
            button.performClick()
            rule.waitForIdle()
            assertEquals("${layout.name}: Send sends both lines once", listOf("line one\nline two"), sent)
        }
    }
}
