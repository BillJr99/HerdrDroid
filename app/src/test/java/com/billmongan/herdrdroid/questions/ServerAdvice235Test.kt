package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.adviceActive
import com.billmongan.herdrdroid.plugins.adviceSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAdvice235Test {
    @Test fun progressShowsOnlyElapsedSeconds() {
        assertEquals("Recommendation on its way (coordinator asked 20 s ago)", com.billmongan.herdrdroid.plugins.adviceProgress(100, 120))
        assertEquals("Recommendation on its way (agy asked 20 s ago)", com.billmongan.herdrdroid.plugins.adviceProgress(100, 120, "agy"))
    }

    /** hd-advice-coverage-1231: fixed reason codes render as plain English, never question words. */
    @Test fun reasonCodesRenderInPlainEnglish() {
        assertEquals("Not sent to the coordinator: the text looks private or secret.",
            com.billmongan.herdrdroid.plugins.adviceReasonLine("secret in the text"))
        assertEquals("Not sent to the coordinator: part of the prompt is cut off.",
            com.billmongan.herdrdroid.plugins.adviceReasonLine("cut"))
        assertEquals("Waiting for an eligible coordinator.",
            com.billmongan.herdrdroid.plugins.adviceReasonLine("waiting for coordinator"))
        assertEquals("The coordinator's recommendation did not match a valid choice; asked to fix it.",
            com.billmongan.herdrdroid.plugins.adviceReasonLine("file rejected (wrong option)"))
    }

    /** hd-advice-coverage-1231: reasons of 201 to 400 chars are accepted and trimmed for display; over 400 rejected. */
    @Test fun longReasonUpTo400AcceptedAndTrimmed() {
        val longReason = "A".repeat(250)
        val ok = readQuestionHints(
            "coordinator/$id " + JSONObject().put("v", 2).put("id", id).put("digest", digest).put("pane", "p")
                .put("question", "Which color?").put("answer", "Red").put("reason", longReason).put("by", "lead"),
            listOf(q), "lead")[q]
        assertEquals("Red", ok?.answer)
        assertTrue((ok?.reason?.length ?: 999) <= 200)
        assertTrue(ok?.reason?.endsWith("...") == true)

        val tooLong = readQuestionHints(
            "coordinator/$id " + JSONObject().put("v", 2).put("id", id).put("digest", digest).put("pane", "p")
                .put("question", "Which color?").put("answer", "Red").put("reason", "A".repeat(401)).put("by", "lead"),
            listOf(q), "lead")
        assertTrue(tooLong.isEmpty())
    }

    /** hd-advice-coverage-1231 point 7: worker prose file (no options) fills phone prose card with Yes/No options. */
    @Test fun workerProseFileFillsPhoneProseCard() {
        val prose = AdviceQuestion("227ed051" + "0".repeat(24), "b".repeat(64), pane, "Push now?", listOf("Yes", "No"), "",
            prose = com.billmongan.herdrdroid.ui.TextQuestion("Push now?", "Push now?", emptyList()))
        val reply = readQuestionHints(
            "coordinator/$id " + JSONObject().put("v", 2).put("id", id).put("digest", digest).put("pane", "p")
                .put("question", "Push now?").put("answer", "yes").put("reason", "CI is green.").put("by", "lead"),
            listOf(prose), "lead")[prose]
        assertEquals("Yes", reply?.answer)
    }

    /** hd-advice-coverage-1231 M4: shared fixture verifying phone sourceKey matches plugin info.keys hash. */
    @Test fun multiQuestionSetSourceKeyMatchesPluginInfoKeys() {
        val paneQ = Pane("q", "t", "w", "claude", Status.NEEDS_YOU, "", "", tabLabel = "q")
        val q2 = AdviceQuestion("local2", "localhash2", paneQ, "Which targets?", listOf("Linux", "macOS"), "")
        // Exact SHA-256 of "q:Which targets?" verified in test_hd_advice_coverage.py::test_m4_shared_source_key_published_for_all_set_questions
        assertEquals("ba5603a4ec30c18d1b29d81179580ab3baa4660fb72f386837bba21a31593828",
            com.billmongan.herdrdroid.plugins.adviceHash(q2.sourceKey))
    }

    /** hd-waiting-speed-1231: the stall line is the plugin's reason and elapsed seconds, never the item's text. */
    @Test fun aStallSaysTheReasonAndTheElapsedSeconds() {
        assertEquals("The lead is in its own menu (75 s).",
            com.billmongan.herdrdroid.plugins.stalledLine(
                JSONObject().put("reason", "menu").put("pane", "lead").put("since", 1000L), 1075L))
        assertEquals("The lead is busy (60 s).",
            com.billmongan.herdrdroid.plugins.stalledLine(
                JSONObject().put("reason", "busy").put("pane", "lead").put("since", 1000L), 1060L))
        assertEquals("No coordinator can take this yet (90 s).",
            com.billmongan.herdrdroid.plugins.stalledLine(
                JSONObject().put("reason", "none").put("pane", "").put("since", 1000L), 1090L))
    }

    private val pane = Pane("p", "t", "w", "agent", Status.NEEDS_YOU, "", "", tabLabel = "worker")
    private val q = AdviceQuestion("local", "localhash", pane, "Which color?", listOf("Red", "Blue"), "")
    private val digest = "a".repeat(64)
    private val id = "P-" + digest.take(16)
    private fun read(answer: Any = "Red", question: String = " Which  \ncolor? ", source: String = "p",
                     author: String = "lead", expected: String = "lead", hash: String = digest, file: String = id) = readQuestionHints(
        "coordinator/$file " + JSONObject().put("v", 2).put("id", id).put("digest", hash).put("pane", source)
            .put("question", question).put("answer", answer).put("reason", "It stands out.").put("by", author),
        listOf(q), expected)

    @Test fun idleBackupReplyCountsOnlyForItsRecordedRoute() {
        val file = CoordinatorFile(name = "lead", order = listOf("lead", "backup", "public"), publicOnly = listOf("public"))
        for (mode in listOf(AdviceMode.IDLE, AdviceMode.ALWAYS)) {
            val author = "backup"
            assertTrue(mode.acceptsRoutedReply(file, author, asked = true))
            assertEquals("Red", read(author = author, expected = author)[q]?.answer)
            assertTrue(read(author = "worker", expected = author).isEmpty())
            assertTrue(!mode.acceptsRoutedReply(file, author, asked = false))
            assertTrue(!mode.acceptsRoutedReply(file, "public", asked = true))
            assertTrue(!mode.acceptsRoutedReply(file, "other", asked = true))
        }
        assertTrue(!AdviceMode.NEVER.acceptsRoutedReply(file, "backup", asked = true))
    }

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

    @Test fun wrappedOptionMustBeLongEnoughAndUnique() {
        val menu = q.copy(options = listOf("Open the folder", "Open the file"))
        assertEquals(null, menu.serverOption("Open the"))
        assertEquals(null, menu.serverOption("Open"))
        assertEquals("Open the file", menu.serverOption("Open   the fi"))
    }

    @Test fun onlyLiveWorkerTakesOver() {
        val status = JSONObject().put("ok", true).put("interface", 1).put("id", "herdrdroid.advice")
            .put("running", true).put("last_round", 1000L)
        assertTrue(adviceActive(status, 1060))
        assertTrue(!adviceActive(status, 1091))
        assertTrue(!adviceActive(status, 900))
        assertTrue(!adviceActive(status.put("running", false), 1060))
    }

    @Test fun unknownPrivacySendsModeOnly() {
        val unknown = adviceSettings(AdviceMode.NEVER, null, listOf("builder"))
        assertEquals("never", unknown.getString("mode"))
        assertEquals(1, unknown.length())
        val known = adviceSettings(AdviceMode.IDLE, listOf("restricted"), listOf("builder", "builder"))
        assertEquals("restricted", known.getJSONArray("private").getString(0))
        assertEquals(1, known.getJSONArray("agents").length())
        assertTrue(!adviceSettings(AdviceMode.ALWAYS, emptyList(), emptyList()).has("agents"))
    }

    @Test fun sealedKeysBindTheServerOccupantLeadAndOptions() {
        for (other in listOf(q.copy(serverId = "other"), q.copy(pane = pane.copy(sessionId = "new")),
            q.copy(options = listOf("Red")), q.copy(question = "Why?")))
            assertTrue(q.keptKey("lead") != other.keptKey("lead"))
        assertTrue(q.keptKey("lead") != q.keptKey("backup"))
    }
}
