package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.plugins.PluginSetting
import com.billmongan.herdrdroid.plugins.automaticPatch
import com.billmongan.herdrdroid.plugins.confirmedAutomatic
import com.billmongan.herdrdroid.plugins.adviceSettings
import com.billmongan.herdrdroid.plugins.supportsAutoAnswer
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.AUTO_ANSWER_APPROVALS_WARNING
import com.billmongan.herdrdroid.ui.AUTO_ANSWER_QUESTIONS_CONFIRM
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.10 (hd238-auto-answer): the two default-off toggles, their
 * confirmations, and the flags the worker reads.
 */
@RunWith(AndroidJUnit4::class)
class AutoAnswer238Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun raw() = app.getSharedPreferences("app", Context.MODE_PRIVATE)

    @Test fun togglesDefaultOff() {
        raw().edit().remove("autoAnswerQuestions").remove("autoAnswerApprovals").apply()
        val prefs = AppPrefs(app)
        assertTrue(prefs.autoAnswerQuestions.isEmpty())
        assertTrue(prefs.autoAnswerApprovals.isEmpty())
    }

    @Test fun togglesRoundTrip() {
        val prefs = AppPrefs(app)
        try {
            prefs.autoAnswerQuestions = setOf("s1")
            prefs.autoAnswerApprovals = setOf("s1", "s2")
            assertEquals(setOf("s1"), AppPrefs(app).autoAnswerQuestions)
            assertEquals(setOf("s1", "s2"), AppPrefs(app).autoAnswerApprovals)
        } finally {
            prefs.autoAnswerQuestions = emptySet()
            prefs.autoAnswerApprovals = emptySet()
        }
    }

    @Test fun flagsStayOutWhenOff() {
        val body = adviceSettings(AdviceMode.ALWAYS, null, listOf("builder"))
        assertTrue(!body.has("auto_answer_questions"))
        assertTrue(!body.has("auto_answer_approvals"))
    }

    @Test fun flagsReachTheWorkerWhenOn() {
        val body = adviceSettings(AdviceMode.ALWAYS, null, listOf("builder"), autoQuestions = true)
        assertTrue(body.getBoolean("auto_answer_questions"))
        assertTrue(!body.has("auto_answer_approvals"))
        val both = adviceSettings(AdviceMode.ALWAYS, null, emptyList(), autoQuestions = true, autoApprovals = true)
        assertTrue(both.getBoolean("auto_answer_questions"))
        assertTrue(both.getBoolean("auto_answer_approvals"))
    }

    @Test fun onlyTheNewWorkerTakesTheFlags() {
        assertTrue(supportsAutoAnswer(JSONObject().put("version", "1.5.0")))
        assertTrue(!supportsAutoAnswer(JSONObject().put("version", "1.4.1")))
        assertTrue(!supportsAutoAnswer(JSONObject()))
        assertTrue(!supportsAutoAnswer(JSONObject().put("version", "banana")))
    }

    @Test fun installingRecommendationsCannotEnableAutomaticAnswers() {
        assertTrue(com.billmongan.herdrdroid.plugins.AppPlugin.ADVICE.switches.isEmpty())
    }

    @Test fun delayAndPendingVetoSurviveRestartForJustOneServer() {
        val prefs = AppPrefs(app)
        prefs.setAutoMinutes("timed", 7)
        prefs.saveAutoIds("timed", "hold", setOf("event"))
        val restarted = AppPrefs(app)
        assertEquals(7, restarted.autoMinutes("timed"))
        assertEquals(10, restarted.autoMinutes("different"))
        assertEquals(setOf("event"), restarted.autoIds("timed", "hold"))
        assertTrue(restarted.autoIds("different", "hold").isEmpty())
        assertTrue(restarted.autoIds("timed", "history").isEmpty())
        assertTrue(runCatching { restarted.setAutoMinutes("timed", 0) }.isFailure)
        assertEquals(7, adviceSettings(AdviceMode.ALWAYS, null, emptyList(), autoApprovals = true,
            minutes = restarted.autoMinutes("timed")).getInt("auto_minutes"))
        assertTrue(!adviceSettings(AdviceMode.ALWAYS, null, emptyList()).has("auto_minutes"))
    }

    @Test fun aSecondPhoneOnlyWritesExplicitChangesAndChecksTheReply() {
        val key = "auto_answer_approvals"
        val remote = JSONObject().put(key, true)
        val local = adviceSettings(AdviceMode.ALWAYS, null, emptyList())
        val reconnect = automaticPatch(local, emptySet(), 10)
        assertTrue(reconnect.getBoolean("preserve_auto"))
        assertTrue(!reconnect.has(key))
        val off = automaticPatch(local, setOf(key), 10)
        assertTrue(!off.getBoolean(key))
        assertTrue(!confirmedAutomatic(off, remote, key))
        assertTrue(confirmedAutomatic(off, remote.put(key, false), key))
        assertTrue(!automaticPatch(off, emptySet(), 10).has(key))
    }

    @Test fun manifestKeysExist() {
        assertEquals("auto-answer-questions", PluginSetting.AUTO_ANSWER_QUESTIONS.key)
        assertEquals("auto-answer-approvals", PluginSetting.AUTO_ANSWER_APPROVALS.key)
    }

    @Test fun approvalWarningUsesBillsWords() {
        assertEquals(
            "Allow automatic command approvals on this server? " +
                "The server can approve a command the coordinator recommends without asking you again. " +
                "A mistaken approval could delete files or publish work. " +
                "Requests that need your code will still wait for you.",
            AUTO_ANSWER_APPROVALS_WARNING)
    }

    @Test fun questionsConfirmationSaysWhatHappens() {
        assertTrue(AUTO_ANSWER_QUESTIONS_CONFIRM.contains("without asking you again"))
        assertTrue(AUTO_ANSWER_QUESTIONS_CONFIRM.contains("code"))
    }
}
