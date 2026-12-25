package com.billmongan.herdrdroid.transcript

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * hd235 (the user: "Sometimes answered questions show in chat history twice", the last two on a Claude pane):
 * one real question is one row, forever. A recorded question must pair with the AskUserQuestion tool call from
 * the log, and when the pairing fails both show; the same question asked twice for real stays two rows.
 *
 * These tests are the eleven sequences the fix brief names. Each asserts the number of rows and their keys, so
 * both a duplicate and a lost second ask fail.
 */
class AnsweredOnceTest {
    private val T = 1_800_000_000_000L

    /** A logged text item with a computer-clock time. */
    private fun text(key: String, at: Long) =
        JSONObject().put("k", key).put("t", "text").put("text", key).put("ts", at)

    /** The AskUserQuestion tool call for [question], with [options]. */
    private fun ask(key: String, at: Long, question: String, options: List<String> = listOf("Yes", "No")) =
        JSONObject().put("k", key).put("t", "tool").put("name", "AskUserQuestion")
            .put("ts", at)
            .put("input", JSONObject().put("questions", JSONArray().put(
                JSONObject().put("question", question).put("header", "Pick")
                    .put("multiSelect", false).put("options", JSONArray(options)))))

    /** The app's own record of a question, as [QuestionLog.fromJson] reads it. */
    private fun record(key: String, at: Long, question: String, options: List<String>, answer: String? = null,
                       after: String? = null): QuestionItem = QuestionLog.fromJson(JSONObject()
        .put("k", key).put("state", if (answer == null) "OPEN" else "ANSWERED")
        .put("sig", "sig-$key").putOpt("after", after).put("at", at)
        .put("parts", JSONArray().put(JSONObject().put("q", question)
            .put("options", JSONArray(options)).putOpt("answer", answer))))

    /** A chat of [logs] plus [records]; the keys in order, with a marker for a merged tool call. */
    /** The chat for [logs] with each item's time from the log; `Q` marks a question row, in order. */
    private fun timed(logs: List<JSONObject>, records: List<QuestionItem>, hostOffsetMs: Long = 0L): List<String> {
        val items = logs.mapNotNull { Transcript.toItem(it) }
        val times = HashMap<String, Long>()
        logs.forEachIndexed { i, log -> if (i < items.size && log.has("ts")) times[items[i].key] = log.getLong("ts") }
        return QuestionLog.withQuestions(items, records, times, hostOffsetMs).map {
            when (it) { is QuestionItem -> "Q"; else -> it.key }
        }
    }

    @Test fun answeredInTheAppAndTheLogArrivesLaterIsOneRow() {
        // The app answered and recorded it; the log then arrives with the tool call still open. The call
        // merges with the record, so neither shows twice.
        val logs = listOf(text("m1", T), ask("a1", T + 1_000, "Go on?", listOf("Yes", "No")), text("m2", T + 9_000))
        val rec = record("r1", T + 2_000, "Go on?", listOf("Yes", "No"), answer = "Yes")
        assertEquals(listOf("m1", "Q", "m2"), timed(logs, listOf(rec)))
        assertEquals(1, timed(logs, listOf(rec)).count { it == "Q" })
    }

    @Test fun answeredInTheTerminalIsOneRow() {
        // The answer was typed in the terminal, not sent by the app: no record, so the tool call stands alone.
        val logs = listOf(text("m1", T), ask("a1", T + 1_000, "Go on?"))
        assertEquals(listOf("m1", "Q"), timed(logs, emptyList()))
    }

    @Test fun textCutOrWrappedOnScreenButWholeInTheLogIsOneRow() {
        // The screen showed only part of the question; the log has all of it. They are one call.
        val cut = record("r1", T + 2_000, "Go on? Really?", listOf("Yes", "No"))
        val logs = listOf(text("m1", T), ask("a1", T + 1_000, "Go on? Really, really, really long text that wraps"))
        assertEquals(1, timed(logs, listOf(cut)).count { it == "Q" })
    }

    @Test fun severalQuestionsInOneCallAreSeveralRows() {
        val one = JSONObject().put("question", "First?").put("options", JSONArray(listOf("A", "B")))
        val two = JSONObject().put("question", "Second?").put("options", JSONArray(listOf("C", "D")))
        val call = JSONObject().put("k", "a1").put("t", "tool").put("name", "AskUserQuestion").put("ts", T + 1_000)
            .put("input", JSONObject().put("questions", JSONArray(listOf(one, two))))
        val logs = listOf(text("m1", T), call, text("m2", T + 9_000))
        val items = logs.mapNotNull { Transcript.toItem(it) }
        val out = QuestionLog.withQuestions(items, emptyList(), mapOf("m1" to T, "a1" to T + 1_000, "m2" to T + 9_000))
        assertEquals(2, out.count { it is QuestionItem })
    }

    @Test fun multiSelectIsOneRow() {
        val call = JSONObject().put("k", "a1").put("t", "tool").put("name", "AskUserQuestion").put("ts", T + 1_000)
            .put("input", JSONObject().put("questions", JSONArray().put(
                JSONObject().put("question", "Which?").put("multiSelect", true)
                    .put("options", JSONArray(listOf("A", "B", "C"))))))
        val logs = listOf(text("m1", T), call)
        val rec = record("r1", T + 2_000, "Which?", listOf("A", "B", "C"), answer = "A, B")
        assertEquals(1, timed(logs, listOf(rec)).count { it == "Q" })
    }

    @Test fun typeSomethingAnswerIsOneRow() {
        val call = JSONObject().put("k", "a1").put("t", "tool").put("name", "AskUserQuestion").put("ts", T + 1_000)
            .put("input", JSONObject().put("questions", JSONArray().put(
                JSONObject().put("question", "Which?").put("options", JSONArray(listOf("A", "B"))))))
        val logs = listOf(text("m1", T), call)
        val rec = record("r1", T + 2_000, "Which?", listOf("A", "B"), answer = "something else")
        assertEquals(1, timed(logs, listOf(rec)).count { it == "Q" })
    }

    @Test fun theSameQuestionAskedTwiceForRealStaysTwoRows() {
        val first = record("r1", T + 1_000, "Ship it?", listOf("Yes", "No"), answer = "No")
        val second = record("r2", T + 60_000, "Ship it?", listOf("Yes", "No"), answer = "Yes")
        val logs = listOf(text("m1", T), ask("a1", T + 900, "Ship it?"), text("m2", T + 30_000),
                          ask("a2", T + 59_000, "Ship it?"), text("m3", T + 90_000))
        val out = timed(logs, listOf(first, second))
        assertEquals(2, out.count { it == "Q" })
        assertEquals(listOf("m1", "Q", "m2", "Q", "m3"), out)
    }

    @Test fun aQuestionReadTwiceWhileTheScreenRedrewIsOneRow() {
        // Two records from two reads of one dialog, one tool call. The second read must replace, not add.
        val again = record("r1b", T + 3_000, "Go on?", listOf("Yes", "No"), answer = "Yes")
        val logs = listOf(text("m1", T), ask("a1", T + 1_000, "Go on?"))
        assertEquals(1, timed(logs, listOf(again)).count { it == "Q" })
    }

    @Test fun clockSkewEitherWayIsStillOneRow() {
        // The phone is ahead of the computer by 5 minutes and behind by 5 minutes.
        val logs = listOf(text("m1", T), ask("a1", T + 1_000, "Go on?"))
        val ahead = record("r1", T + 1_000, "Go on?", listOf("Yes", "No"), answer = "Yes")
        for (skew in listOf(300_000L, -300_000L)) {
            val items = logs.mapNotNull { Transcript.toItem(it) }
            val times = mapOf("m1" to T, "a1" to T + 1_000)
            val out = QuestionLog.withQuestions(items, listOf(ahead), times, skew)
            assertEquals("offset $skew", 1, out.count { it is QuestionItem })
        }
    }

    @Test fun aCompactedOrReloadedLogKeepsOneRow() {
        val rec = record("r1", T + 2_000, "Go on?", listOf("Yes", "No"), answer = "Yes")
        val logs = listOf(text("m1", T), ask("a1", T + 1_000, "Go on?"), text("m2", T + 9_000))
        // Re-read the whole log (compaction dropped the early part) and load it again through the codec.
        var c = CachedChat(emptyList(), "", false, null).withRead(
            TranscriptRead(true, null, "{}", true, false, null, logs), T)
        val first = QuestionLog.withQuestions(c.items, listOf(rec), c.times)
        assertEquals(1, first.count { it is QuestionItem })
        c = ChatCodec.decode(ChatCodec.encode(c))!!.withRead(
            TranscriptRead(true, null, "{}", true, false, null, logs), T + 10_000)
        assertEquals(1, QuestionLog.withQuestions(c.items, listOf(rec), c.times).count { it is QuestionItem })
    }

    @Test fun anAppRestartBetweenTheAnswerAndTheLogKeepsOneRow() {
        // The answer is recorded on the phone; the log arrives only after a restart with the chat reloaded.
        val rec = record("r1", T + 2_000, "Go on?", listOf("Yes", "No"), answer = "Yes")
        val c = CachedChat(emptyList(), "", false, null).withRead(
            TranscriptRead(true, null, "{}", true, false, null,
                listOf(text("m1", T), ask("a1", T + 1_000, "Go on?")), T + 5_000))
        assertEquals(1, QuestionLog.withQuestions(c.items, listOf(rec), c.times).count { it is QuestionItem })
    }

    @Test fun aProseQuestionAnsweredByATypedMessageIsOneRow() {
        // No tool call: the question came from prose. The record still stands alone, once.
        val rec = record("r1", T + 2_000, "What next?", emptyList(), answer = "keep going")
        val logs = listOf(text("m1", T), text("m2", T + 9_000))
        assertEquals(listOf("m1", "Q", "m2"), timed(logs, listOf(rec)))
        assertEquals(1, timed(logs, listOf(rec)).count { it == "Q" })
    }
}
