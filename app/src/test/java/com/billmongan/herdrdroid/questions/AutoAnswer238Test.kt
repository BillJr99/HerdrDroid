package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginSetting
import com.billmongan.herdrdroid.plugins.adviceSettings
import com.billmongan.herdrdroid.plugins.supportsAutoAnswer
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.AUTO_ANSWER_APPROVALS_WARNING
import com.billmongan.herdrdroid.ui.AUTO_ANSWER_QUESTIONS_CONFIRM
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.10 (hd238-auto-answer, slice 1): the two default-off toggles, their
 * confirmations, and the flags the worker reads. No send path yet.
 */
@RunWith(AndroidJUnit4::class)
class AutoAnswer238Test {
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

    @Test fun manifestKeysExist() {
        assertEquals("auto-answer-questions", PluginSetting.AUTO_ANSWER_QUESTIONS.key)
        assertEquals("auto-answer-approvals", PluginSetting.AUTO_ANSWER_APPROVALS.key)
    }

    @Test fun masterSwitchNeverTouchesAutomaticAnswers() {
        val switches = AppPlugin.ADVICE.switches
        assertTrue(PluginSetting.AUTO_ANSWER_QUESTIONS !in switches)
        assertTrue(PluginSetting.AUTO_ANSWER_APPROVALS !in switches)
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
