package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 2.2.20: a question a short pane shows one option of is completed from the agent's log, and only when it is that one. */
class WholeQuestion2220Test {
    private val text = "Before I change the release pipeline I need one decision about the nightly build cache. The job takes about 47 minutes " +
        "today and 31 of those are spent re-downloading dependencies. Option A keeps the cache in a named volume, fast but it can grow past " +
        "12 GB. Option B rebuilds from scratch each night, slow but clean. Option C uses a remote cache keyed by the lockfile hash, which " +
        "needs a small server. Option D is a named volume wiped every Sunday. The weekly full rebuild stays as it is whatever you pick. " +
        "Which one should the nightly job use?"
    private val options = listOf(
        "Named volume" to "Fast, but the volume can grow past 12 GB.", "Rebuild nightly" to "Slow but always clean.",
        "Remote cache" to "Needs a small cache server kept running.", "Volume wiped Sundays" to "Fast on weekdays, clean once a week.")

    private fun inputs(q: String = text, opts: List<Pair<String, String>> = options) = mapOf(
        "codex" to JSONObject().put("questions", JSONArray().put(JSONObject().put("title", q).put("options", JSONArray(opts.map { "${it.first} ${it.second}" })))),
        "copilot" to JSONObject().put("message", q).put("requestedSchema", JSONObject().put("properties", JSONObject().put("cache",
            JSONObject().put("title", "Choice").put("oneOf", JSONArray(opts.map { JSONObject().put("const", it.first).put("title", "${it.first}: ${it.second}") }))))),
        "grok" to JSONObject().put("questions", JSONArray().put(JSONObject().put("question", q)
            .put("options", JSONArray(opts.map { JSONObject().put("label", it.first).put("description", it.second) })))),
    )

    private fun screen(agent: String, name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215-tall/$agent/$name.visible.ansi")) { "$agent/$name" }.readText()

    private fun whole(agent: String, name: String, ask: LoggedAsk): LoggedQuestion? {
        return wholeQuestion(screen(agent, name), ask)
    }

    @Test fun everyOptionAndTheWholeTextAreThereForEachAgent() {
        for ((agent, input) in inputs()) for (name in listOf("tall-44x21", "tall-44x21-down")) {
            val q = whole(agent, name, loggedAskOf(input.toString())!!)
            assertNotNull("$agent/$name", q)
            assertEquals(text, q!!.question)
            assertEquals(4, q.labels.size)
        }
    }

    @Test fun anotherQuestionIsNeverShownBesideTheCard() {
        val other = options.map { (l, d) -> "Other $l" to d }
        for (agent in inputs().keys) {
            assertNull(agent, whole(agent, "tall-44x21", loggedAskOf(inputs(opts = other)[agent].toString())!!))
            assertNull(agent, whole(agent, "tall-44x21", loggedAskOf(inputs(q = "Which colour should the new button have on the start page?")[agent].toString())!!))
            // The same options in another order: the number on the screen decides.
            if (agent != "copilot") assertNull(agent, whole(agent, "tall-44x21", loggedAskOf(inputs(opts = options.reversed())[agent].toString())!!))
        }
    }

    @Test fun aScreenThatShowsItAllOrNoQuestionGetsNothing() {
        for ((agent, input) in inputs()) for (name in listOf("tall-134x47", "after-esc"))
            assertNull("$agent/$name", whole(agent, name, loggedAskOf(input.toString())!!))
    }

    @Test fun rowsAboveAGapProveNothing() {
        val ask = loggedAskOf(inputs().getValue("codex").toString())!!
        assertNotNull(wholeQuestion(screen("codex", "tall-44x21"), ask))
        assertNull(wholeQuestion(screen("codex", "tall-44x21") + "\n" + PANE_ROWS_GAP + "\n  › 2. Rebuild nightly", ask))
    }

    @Test fun twoQuestionsThatBothFitShowNeither() {
        val q = LoggedQuestion(null, text, false, options.map { it.first }, options.map { it.second })
        assertNull(whole("codex", "tall-44x21", LoggedAsk(listOf(q, q))))
    }

    @Test fun anApprovalIsNeverAQuestion() {
        for (input in listOf("""{"command":"rm -r build"}""", "", "not json", """{"questions":[]}""")) assertNull(loggedAskOf(input))
    }
}
