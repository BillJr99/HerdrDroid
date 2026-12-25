package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest.Fixture
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class MsgBehindQuestion235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun claude() = bothViews("claude", "/captures/claude-2214-composer/question.txt")
    @Test fun claudeLongQuestion() = bothViews("claude", "/longask/first.txt")
    @Test fun codex() = bothViews("codex", "/captures/hd2215/codex/32-narrow-question.ansi")
    @Test fun copilot() = bothViews("copilot", "/captures/hd2215-keys/copilot/07-q2.ansi")
    @Test fun grok() = bothViews("grok", "/captures/hd2215-keys/grok/02-question.ansi", listOf("1"))
    @Test fun openCode() = bothViews("opencode", "/captures/hd2215/opencode/30-narrow-question.ansi", listOf("1"))
    @Test fun omp() = bothViews("omp", "/captures/hd2215/omp/30-narrow-question.txt")
    @Test fun hermesClarify() = bothViews("hermes", "/captures/hd2215-submit/hermes/long-other-editor.ansi",
        listOf("text:Anna does it", "enter"))

    @Test fun aVoiceMessageWaitsForTheSameOccupant() {
        val f = Fixture("claude", resource("/captures/claude-2214-composer/question.txt"))
        try {
            f.foreground(true)
            f.readSelectedPane()
            val target = checkNotNull(f.vm.voiceTarget())
            val result = kotlinx.coroutines.runBlocking { f.vm.sendVoiceMessage(target, "next task") { true } }
            assertEquals(com.billmongan.herdrdroid.herdr.VOICE_QUEUED, result)
            assertEquals(f.vm.pane("p1"), f.vm.queued.single().occupant)
            assertTrue(f.sent.isEmpty())
        } finally { f.vm.clearForTest() }
    }

    private fun resource(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

    private fun bothViews(agent: String, path: String, answer: List<String> = listOf("enter")) {
        for (terminalView in listOf(false, true)) {
            val f = Fixture(agent, resource(path))
            try {
                with(f) {
                    recordPrompts = true
                    vm.submitReceiptPause = {}
                    if (path == "/longask/first.txt") loadLongAsk()
                    repeat(3) { readSelectedPane() }
                    val terminalFrame = if (terminalView) readTerminal() else null
                    val card = if (path == "/longask/first.txt")
                        checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
                    else shown()
                    val target = checkNotNull(vm.cardTarget("p1"))
                    val context = "$path terminalView=$terminalView"
                    val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", card, target,
                        terminalView = terminalView, terminal = terminalFrame)
                    assertEquals(context, ComposerRoute.QUEUED, route)
                    vm.queuePass()
                    shadowOf(Looper.getMainLooper()).idle()
                    assertEquals(context, emptyList<String>(), sent)
                    assertEquals(context, "hello", vm.queued.single().text)
                    assertEquals(context, target.pane, vm.queued.single().occupant)
                    assertNull(context, vm.chatAnswerDraft(vm.current?.id, "p1"))

                    if (card.hermesTypedClarify) {
                        afterText = resource("/captures/hd2215-submit/hermes/long-other-after.ansi")
                        vm.answerTyped(target, card, null, "Anna does it") {}
                    } else {
                        afterSend = "Done."
                        vm.answerChoice("p1", card, card.choices.first(), target = target)
                    }
                    drainWithTime { !vm.answerInFlight("p1") }
                    assertEquals("$context ${vm.notice}", answer, sent)
                    assertEquals(context, "hello", vm.queued.single().text)
                    showIdleComposer(agent)
                    vm.queuePass()
                    drainWithTime { vm.queued.isEmpty() || vm.pendingSends.any { it.waiting } || vm.error != null }
                    assertTrue("$context ${vm.queued} ${vm.error}", vm.queued.isEmpty())
                    vm.queuePass()
                    shadowOf(Looper.getMainLooper()).idle()
                    val message = sent.drop(answer.size)
                    // Copilot and Oh My Pi clear the composer in the same command as the prompt.
                    assertTrue("$context $sent", message == listOf("text:hello", "enter") ||
                        message == listOf("prompt:hello") || message.singleOrNull()?.let {
                            it.startsWith("prompt:") && it.endsWith("'hello")
                        } == true)
                }
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    private fun Fixture.loadLongAsk() {
        vm.transcriptPane = "p1"
        val state = AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(vm)
        @Suppress("UNCHECKED_CAST")
        (state as MutableState<List<Item>>).value = listOf(ToolItem("ask", "ask", "AskUserQuestion",
            "AskUserQuestion", "ask", resource("/longask/ask.json"), null, null, null, ToolState.RUNNING))
    }

    private fun Fixture.showIdleComposer(agent: String) {
        val capture = if (agent == "omp") "live-2026-11-20-composer" else "live-2026-11-30-empty"
        val empty = resource("/screens/$agent/$capture/empty.ansi")
        vm.transcriptPane = null
        status(Status.IDLE)
        ansiOverride = empty
        frame = stripAnsi(empty).trimEnd()
        afterSend = frame
        readSelectedPane()
    }
}
