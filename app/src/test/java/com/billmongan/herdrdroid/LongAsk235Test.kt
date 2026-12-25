package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.LoggedAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LongAsk235Test {
    @get:Rule val idle = IdleMainLooperRule()

    private fun load(name: String) = checkNotNull(javaClass.getResource("/longask/$name")).readText()
    private val input = load("ask.json")
    private val question = checkNotNull(LoggedAsk.parse(input)).questions.single()

    @Test fun first() = checkScreen("first")
    @Test fun down1() = checkScreen("down1")
    @Test fun down3() = checkScreen("down3")
    @Test fun pageup() = checkScreen("pageup")
    @Test fun notifications() = checkScreen("notifications")

    private fun checkScreen(name: String) {
        val screen = load("$name.txt").trimEnd()
        val f = Add34FixR1Vm2216Test.Fixture("claude", screen)
        val vm = f.vm
        try {
            f.recentResult = ExecResult(0, screen, "")
            f.setVmField("transcriptPane", "p1")
            f.setVmState("transcriptItems", listOf(
                ToolItem("t1", "c1", "AskUserQuestion", "AskUserQuestion", "other", input, null, null, null, ToolState.RUNNING),
            ))
            repeat(2) { f.readSelectedPane() }
            val parsed = vm.cardParse("p1", vm.paneText)
            val chat = vm.questionCardFor("p1", parsed, "claude", vm.paneText)
            val waiting = runBlocking { vm.wholeCard("fixture", "p1") }
            val status = vm.shownStatus(vm.panes.single())
            val cards = mapOf("parse" to parsed, "chat" to chat, "waiting" to waiting)
            fun whole(p: Prompt?) = p != null && !p.terminalReview && p.choices.size == 5 &&
                p.choices.take(4).map { it.label } == question.labels &&
                p.shownParts().blocks.any { it.text == question.question }
            val evidence = cards.mapValues { (_, p) ->
                p?.let { "whole=${whole(it)} length=${it.question.length} choices=${it.choices.size} review=${it.terminalReview}" }
            }
            assertTrue("$name $evidence agents=$status", cards.values.all(::whole) && status == Status.NEEDS_YOU)
        } finally {
            vm.clearForTest()
        }
    }
}
