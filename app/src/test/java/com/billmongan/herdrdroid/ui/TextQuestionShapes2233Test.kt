package com.billmongan.herdrdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.2.33: the shapes of questions an agent ends a message with. */
class TextQuestionShapes2233Test {
    private fun of(vararg paragraphs: String) = TextQuestion.of(paragraphs.joinToString("\n\n"))
    private fun labels(q: TextQuestion?) = q?.choices?.map { it.label }

    @Test fun quotedQuestionInsideAnUpdateDoesNotAskTheReader() {
        val item = """- HerdrDroid: Claude's "How is Claude doing this session?" survey will no longer count as a question waiting for you. I've read that fix and it's right. It still needs a full test run before it merges."""
        assertNull(of(item))
        assertNull(of("Two updates.\n- The build passed.\n$item"))
        val ask = """Should I hide the "How is Claude doing this session?" survey?"""
        assertEquals(ask, of(item, ask)?.question)
        assertNull(of("The ‘Should we merge?’ prompt is gone."))
    }

    @Test fun ompProbeNarrationDoesNotAskTheReader() {
        val probe = "The turn still doesn't end. Let me probe directly: is the worker running, and does  _loud_at  advance?"
        assertNull(TextQuestion.of(probe, "omp"))
        assertNull(TextQuestion.of(probe.replace(": ", ":\n"), "omp"))
        for (agent in listOf("omp", "codex")) {
            assertNotNull(TextQuestion.of("Let me check: should we publish the release now?", agent))
            assertNotNull(TextQuestion.of("Let me verify: is that OK?", agent))
        }
        assertNotNull(TextQuestion.of("Is the worker running?", "omp"))
        assertNotNull(TextQuestion.of("Let me probe directly: can you check the worker?", "omp"))
        assertNotNull(TextQuestion.of("Let me probe directly: is it running? Should I restart it?", "omp"))
    }

    @Test fun `a list of decisions is one card with every question`() {
        val q = of("Both beds are dug.", "**Your decisions:**\n1. Pull the old stakes?\n2. Keep the net, since it is small?\n3. Water the seedlings? The can is full.")
        assertEquals(listOf("1. Pull the old stakes?", "2. Keep the net, since it is small?", "3. Water the seedlings? The can is full."), q?.questions)
        assertEquals(emptyList<String>(), labels(q))
    }

    @Test fun `a list of decisions with a recommendation under it`() {
        val q = of("**Your decisions, replacing the earlier list:**\n1. **Prune these now?** The plum and the fig.\n2. **Skip the second dig,** an hour of work at most?", "I recommend yes to both.")
        assertEquals(2, q?.questions?.size)
    }

    @Test fun `questions in separate paragraphs are all asked`() {
        val q = of("The two earlier questions are still open.", "Should the helper mend the gate latch now? That means a new screw and a short trim.", "May I empty the rain barrel?")
        assertEquals(listOf("Should the helper mend the gate latch now?", "May I empty the rain barrel?"), q?.questions)
        assertEquals(emptyList<String>(), labels(q))
    }

    @Test fun `a still open line between two questions`() {
        val q = of("Should I sow the peas now?", "The other decision is still open.", "Should the mulch also cover the path?")
        assertEquals(2, q?.questions?.size)
    }

    @Test fun `a question a report answers itself is not asked again`() {
        val q = of("Did the old hose reach? No, it stopped at the shed.", "Should I join a second one?")
        assertEquals(listOf("Should I join a second one?"), q?.questions)
        assertEquals(listOf("Yes", "No"), labels(q))
    }

    @Test fun `a list of points above an either or gives no buttons of its own`() {
        val q = of("- **Soil:** damp.\n- **Sun:** all afternoon.", "The bed question is still open: should I plant it now, or wait until the frost is over?")
        assertNotNull(q)
        assertEquals(listOf("Plant it now", "Wait until the frost is over"), labels(q))
    }

    @Test fun `a numbered list above a plain either or stays no buttons for it`() {
        assertEquals(listOf("Paint it red", "Blue"), labels(of("Done:\n1. sanded\n2. primed", "Should I paint it red or blue?")))
    }

    @Test fun `options given to someone else are no card`() {
        assertNull(of("The soil test came back.", "I've given the gardener two options on the note:\n- **A:** they lime the bed.\n- **B:** they leave it for spring.", "Until then the bed stays bare."))
    }

    @Test fun `what next over a list are buttons, and a plan is none`() {
        assertEquals(listOf("Number them", "Water them"), labels(of("There are 12 trees.", "What next?", "1. Number them\n2. Water them")))
        assertEquals(listOf("Dig", "Rest"), labels(of("Done.", "So, what should we do now?", "1. Dig\n2. Rest")))
        assertNull(of("Done.", "What's next:", "1. Dig\n2. Rest"))
        assertNull(of("Done.", "What changed?", "1. The gate\n2. The path"))
    }

    /** 2.3.5: steps to follow and things that are done are no answers. */
    @Test fun `instructions and finished lists are no buttons, before or after the question`() {
        for (ask in listOf("How do you install the app?", "What should you do next?", "Where do we keep the seeds?", "When should we water?")) {
            assertNull(ask, of("The shed is open.", ask, "1. Download the package\n2. Open the installer"))
            assertEquals(ask, emptyList<String>(), labels(of("1. Download the package\n2. Open the installer", ask)).orEmpty())
        }
        for (ask in listOf("What next?", "What should we do next?", "So, what now?"))
            assertEquals(ask, emptyList<String>(), labels(of("1. Dug the bed\n2. Watered it", ask)).orEmpty())
        assertEquals("one that points at the list still has them", listOf("The bed", "The path"), labels(of("1. The bed\n2. The path", "Which one first?")))
    }

    /** The list of agents that wait left it out, although its card had buttons. */
    @Test fun `what next waits for you only with its answers under it`() {
        assertEquals(true, of("There are 12 trees.", "What next?", "1. Number them\n2. Water them")?.waits)
        for (ask in listOf("What next?", "Anything else?", "Sounds good?")) assertEquals(ask, false, of("There are 12 trees.", ask)?.waits)
        assertEquals("a finished list", false, of("1. Dug the bed\n2. Watered it", "What next?")?.waits)
    }

    @Test fun `an option keeps the rows under it`() {
        val q = of("Which one next?", "1. Review\n   the open plan\n2. Publish")
        assertEquals(listOf("Review", "Publish"), labels(q))
        assertEquals("Review the open plan", q?.choices?.first()?.full)
    }

    @Test fun `ways forward are buttons`() {
        val q = of("The gate was locked.", "**Ways forward:**\n- **A:** you leave the key by the door.\n- **B:** the neighbour opens it.\n- **Either way:** please tell the driver.")
        assertEquals(listOf("A: you leave the key by the door.", "B: the neighbour opens it."), labels(q))
    }

    @Test fun `write a word to start`() {
        val q = of("Nothing has been dug yet.", "Unlock the shed when you're ready, then write \"go\". I'll start with the north bed.")
        assertEquals(listOf("go"), labels(q))
        assertEquals("go", q?.choices?.single()?.send)
    }

    @Test fun `reply yes to something`() {
        assertEquals(listOf("yes"), labels(of("The seedlings are hardened off.", "Reply yes to plant them.")))
    }

    @Test fun `talk about a word is no card`() {
        assertNull(of("If you say yes, I'll hold the seeds until it is warm."))
        assertNull(of("The sign will say go when the gate opens."))
        assertNull(of("I'll write go on the label when it sprouts."))
    }

    @Test fun `a consequence may follow a question`() {
        assertNotNull(of("Should I turn the compost? That means ten more minutes."))
    }

    @Test fun `each question of several has its own yes and no`() {
        assertEquals(listOf("Yes", "No"), TextQuestion.choicesFor("1. Should I water now?").map { it.label })
        assertEquals(emptyList<String>(), TextQuestion.choicesFor("Which day suits you?").map { it.label })
    }

    @Test fun `several answers make one reply`() {
        assertEquals("1. Should I water now? Yes\n3. Which day suits you? Friday",
            TextQuestion.reply(listOf("1. Should I water now?", "2. May I empty it?", "Which day suits you?"), listOf("Yes", " ", "Friday")))
    }

    private val report = arrayOf(
        "Watering already follows the **weekly limit**, so nothing changed there. I added four checks and all four passed:",
        "- **At the low mark:** I'm told to write up my notes.\n- **At the high mark:** the job moves to the helper.",
        "**Still running:**\n- the soil test on the second bed\n- the slow count of the seed trays",
        "**The gardener is waiting for an answer from you.** They want to compare two seed lists. It changes nothing in the beds. I recommend approving it.",
    )

    @Test fun `a long report that ends in one question, with a recommendation`() {
        val q = of(*report, "Should I approve the gardener's comparison, just this once?")
        assertEquals(listOf("Yes", "No"), labels(q))
        assertEquals(true, q?.waits)
        assertEquals("Yes", q?.recommended)
    }

    @Test fun `only clear wording marks a button`() {
        assertEquals("Yes", of("Recommended: yes.", "Should I water now?")?.recommended)
        assertEquals("No", of("My recommendation is no.", "Should I water now?")?.recommended)
        assertNull(of("I recommend approving it.", "Should I cancel the order?")?.recommended)
        assertNull(of("I might recommend it, but I am not sure.", "Should I water now?")?.recommended)
        assertNull(of("I recommend approving neither.", "Should I approve it?")?.recommended)
    }

    /** 2.3.7 (the user: "It thought this was a question for me and made a card"). */
    @Test fun `a question for another person is not yours`() {
        val before = TextQuestion.readers
        try {
            TextQuestion.readers = setOf("dana", "ubuntu")
            for (label in listOf("The question for Ana:", "**Question for Ana:**", "One question for Ana Lopez:")) {
                assertNull(label, of("The notes are in.", "$label when the bed is full and right, is \"check it against the plan\" ever a note worth sending, or is it a lost chance?"))
                assertNull(label, of("The notes are in.", label, "Is that note worth sending?"))
            }
            assertNull(of("The notes are in.", "Questions for Ana:\n1. Is the bed full?\n2. Which day suits you?"))
            // Yours: your own name, "you", no name, or a decision about the agent's work.
            for (yours in listOf("The question for Dana: is that note worth sending?", "Question for you: is that note worth sending?",
                "Question for Monday: is the bed full?", "The question: is that note worth sending?", "Question for Ana: should I send her that note?"))
                assertNotNull(yours, of("The notes are in.", yours))
            // The next one is yours again, and only that one is asked.
            assertEquals(listOf("Should I send it?"), of("The question for Ana: is that note worth sending?", "Should I send it?")?.questions)
        } finally { TextQuestion.readers = before }
    }
}
