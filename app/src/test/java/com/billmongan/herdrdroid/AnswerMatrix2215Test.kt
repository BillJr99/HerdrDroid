package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (the user: "make it easy to answer all questions across all providers"): per-harness answer matrix. For every
 * harness with a captured question or approval screen: the card renders with choices, and answering its first
 * choice sends keys through the same delivery path as the card (one send, never a silent no-op).
 */
@RunWith(AndroidJUnit4::class)
class AnswerMatrix2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val kinds = listOf(
        "agy" to "question", "agy" to "approval", "codex" to "question", "copilot" to "question",
        "copilot" to "approval", "grok" to "question", "grok" to "approval", "kiro" to "approval",
        "vibe" to "question", "vibe" to "approval",
    )

    @Test fun everyHarnessRendersAndAnswersItsQuestionsAndApprovals() {
        for ((agent, name) in kinds) {
            val screen = checkNotNull(javaClass.getResource("/screens/$agent/captured-2214-cross-harness/$name.ansi")) { "$agent $name" }.readText().trimEnd()
            val f = SuccessiveCardAnswerTest.Fixture(agent, screen)
            try {
                f.readSelectedPane()
                val prompt = f.displayed()
                assertTrue("$agent $name renders choices", prompt.choices.isNotEmpty())
                // The row the card lists first: Grok's approval box draws its standing row above Yes (2.3.0).
                f.answer(prompt, index = prompt.choices.indexOf(prompt.answerRows().first()))
                f.drainWithTime { !f.vm.answerInFlight("p1") }
                assertTrue("$agent $name: the answer was delivered, not dropped", f.sent.isNotEmpty())
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }
}
