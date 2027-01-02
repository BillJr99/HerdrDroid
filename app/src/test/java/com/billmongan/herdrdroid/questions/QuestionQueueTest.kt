package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.QuestionDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd-async-questions-1231 part 4: the queue's list, its private redaction, a card's choices and what an answer says. */
class QuestionQueueTest {
    private fun item(private: Boolean = false, state: String = "open") = """
        {"v":1,"now":100,"items":[{"id":"QN-0123abcd","digest":"${"0".repeat(64)}",
        "pane":"w9:p1","tab":"w9:t1","agent":"helper","card":"c1","holds_work":false,"created":5,"expires":900,
        "state":"$state","questions":[{"header":"Head","text":"Ship it?","options":[{"label":"Yes","description":"go"},
        {"label":"No","description":"wait"}],"multi":false,"free_text":true,"default":null}],
        "answers":[],"decided_by":null,"delivered":false,"acked":false,"private":$private}]}
    """.trimIndent()

    @Test fun theListParsesAnOpenQuestion() {
        val list = parseQuestionList(item())!!
        assertEquals(1, list.items.size)
        val q = list.items.single()
        assertEquals("QN-0123abcd", q.id)
        assertEquals("Ship it?", q.questions.single().text)
        assertFalse(q.defaulted)
        assertEquals("qn|server|${q.id}|${q.digest}", questionIdentity("server", q))
    }

    @Test fun theAgentsOwnRecommendationTravelsWithTheQuestion() {
        val json = item().replace("\"default\":null",
            "\"default\":null,\"recommended\":\"Yes\",\"recommended_reason\":\"It is the safe way.\"")
        val q = parseQuestionList(json)!!.items.single().questions.single()
        assertEquals(listOf("Yes"), q.recommended)
        assertEquals("It is the safe way.", q.recommendedReason)
        // A question without the fields stays valid and carries no recommendation.
        val plain = parseQuestionList(item())!!.items.single().questions.single()
        assertEquals(emptyList<String>(), plain.recommended)
        assertNull(plain.recommendedReason)
    }

    @Test fun aDefaultedItemKeepsItsChoicesOutOfTheAnswers() {
        val json = item(state = "defaulted").replace("\"answers\":[]",
            "\"answers\":[],\"default_choices\":[{\"question\":0,\"label\":\"No\"}],\"note\":\"No answer from the user.\",\"is_user_answer\":false")
        val q = parseQuestionList(json)!!.items.single()
        assertTrue(q.defaulted)
        assertFalse(q.isUserAnswer)
        assertEquals(emptyList<QuestionAnswer>(), q.answers)
        assertEquals(listOf("No"), q.defaultChoices.map { it.label })
        assertEquals("No answer from the user.", q.note)
    }

    @Test fun anAnswerTheUserGaveIsMarkedAndCarriesDelivery() {
        val json = item().replace("\"state\":\"open\"", "\"state\":\"answered\"")
            .replace("\"decided_by\":null",
                "\"decided_by\":\"app\",\"is_user_answer\":true,\"delivery\":\"sent\",\"delivery_note\":\"to the pane\"")
        val q = parseQuestionList(json)!!.items.single()
        assertTrue(q.isUserAnswer)
        assertEquals("sent", q.delivery)
        assertEquals("to the pane", q.deliveryNote)
    }

    @Test fun aPrivateItemKeepsItsWordsForThePhoneAndRedactsForALog() {
        val q = parseQuestionList(item(private = true))!!.items.single()
        assertEquals("Ship it?", q.questions.single().text)
        val log = q.redacted()
        assertEquals("", log.pane)
        assertEquals("[private]", log.questions.single().header)
        assertEquals("", log.agent)
        assertTrue(questionIdentity("w9:p1", q).startsWith("qn|"))
    }

    @Test fun aBadListIsIgnoredRatherThanCrashing() {
        assertNull(parseQuestionList("not json"))
        assertNull(parseQuestionList("""{"v":2,"items":[]}"""))
        assertNull(parseQuestionList("""{"v":1,"items":[{"id":"x"}]}"""))
    }

    @Test fun everyQuestionNeedsAnAnswerOrASkip() {
        val q = parseQuestionList(item())!!.items.single()
        val two = q.copy(questions = q.questions + q.questions.first().copy(header = "Second"))
        assertNull(QuestionDraft(picks = mapOf(0 to setOf("Yes"))).answers(two))
        val skipped = QuestionDraft(picks = mapOf(0 to setOf("Yes")), skipped = setOf(1)).answers(two)
        assertNotNull(skipped)
        assertEquals(2, skipped!!.size)
        assertTrue(skipped[1].skipped)
    }

    @Test fun multiTakesSeveralChoicesAndFreeTextTakesWords() {
        val q = parseQuestionList(item())!!.items.single().copy(
            questions = listOf(QuestionPrompt("Pick", "Which", listOf(QuestionOption("A", ""), QuestionOption("B", "")),
                multi = true, freeText = false, default = null)))
        val picks = QuestionDraft(picks = mapOf(0 to setOf("A", "B"))).answers(q)
        assertNotNull(picks)
        assertEquals(listOf("A", "B"), picks!!.map { it.label })
        val text = QuestionDraft(texts = mapOf(0 to "other")).answers(q.copy(
            questions = listOf(q.questions.first().copy(multi = false, freeText = true))))
        assertNotNull(text)
        assertEquals("other", text!!.single().text)
        // A multi question cannot be answered with typed text and no pick.
        assertNull(QuestionDraft(texts = mapOf(0 to "other")).answers(q))
    }

    /** The JSON the real `user-question` printed while the contract test drove it, not a hand-written copy. */
    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/questions/$name")?.bufferedReader()?.use { it.readText() }
            ?: error("missing fixture $name")

    @Test fun theRealToolFixturesParse() {
        val open = parseQuestionList(fixture("open-private.json"))!!
        assertTrue(open.items.single().private)
        assertEquals("Ship it?", open.items.single().questions.single().text)
        val redacted = parseQuestionList(fixture("open-redacted.json"))!!
        // The public list omits both the digest and prompts. Never offer an answer for a stub.
        assertTrue(redacted.items.isEmpty())
        val answered = parseQuestionList(fixture("answered.json"))!!.items.single()
        assertTrue(answered.isUserAnswer)
        assertEquals("Later", answered.answers.single().label)
        val ended = parseQuestionList(fixture("ended.json"))!!.items
        assertEquals(listOf("withdrawn", "expired", "defaulted"), ended.map { it.state })
        assertEquals(listOf("Later"), ended.last().defaultChoices.map { it.label })
    }

    @Test fun onlyTheToolAcceptingTheAnswerCountsAsSent() {
        val id = "QN-0123abcd"
        assertEquals(QuestionSaid.Accepted, questionSaid(ExecResult(0, "$id answered by app\n", ""), id))
        assertTrue(questionSaid(ExecResult(1, "", "user-question: $id is already answered") , id) is QuestionSaid.Refused)
        val changed = questionSaid(ExecResult(1, "", "user-question: $id has changed or is gone"), id) as QuestionSaid.Refused
        assertEquals("changed", changed.reason)
    }
}
