package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.plugins.AppPlugin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAdvice235Test {
    private val pane = Pane("p", "t", "w", "agent", Status.NEEDS_YOU, "", "", tabLabel = "worker")
    private val q = AdviceQuestion("local", "localhash", pane, "Which color?", listOf("Red", "Blue"), "")
    private val digest = "a".repeat(64)
    private val id = "P-" + digest.take(16)
    private fun read(answer: Any = "Red", question: String = " Which  \ncolor? ", source: String = "p",
                     author: String = "lead", hash: String = digest, file: String = id) = readQuestionHints(
        "coordinator/$file " + JSONObject().put("v", 2).put("id", id).put("digest", hash).put("pane", source)
            .put("question", question).put("answer", answer).put("reason", "It stands out.").put("by", author),
        listOf(q), "lead")

    @Test fun bundled() = assertTrue(AppPlugin.entries.any { it.key == "advice" && it.id == "herdrdroid.advice" })
    @Test fun serverIdDiffersFromLocalId() {
        assertEquals("Red", read()[q]?.answer)
        assertEquals("Red, Blue", read(JSONArray(q.options))[q]?.answer)
    }
    @Test fun exactCardAndAuthorOnly() {
        assertTrue(read(source = "other").isEmpty())
        assertTrue(read(author = "other").isEmpty())
        assertTrue(read(question = "Which colour?").isEmpty())
        assertTrue(read(hash = "b".repeat(64)).isEmpty())
        assertTrue(read(file = "P-123").isEmpty())
    }
    @Test fun exactOptionsOnly() {
        for (a in listOf("red", "Red ", "Re", "Red or Blue", "Other", JSONArray(listOf("Red", "Red")), JSONArray(listOf("Red", "Other"))))
            assertTrue(read(a).isEmpty())
    }
}
