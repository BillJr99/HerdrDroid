package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.withoutClaudeSurvey
import com.billmongan.herdrdroid.ui.TextQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SessionSurveyTest {
    @get:Rule val idle = IdleMainLooperRule()

    private val title = "How is Claude doing this session?"
    private val survey = "$title\n  1 Bad   2 Fine   3 Good   0 Dismiss"
    private val rows = "$title\n1. Bad\n2. Fine\n3. Good\n0. Dismiss"

    @Test fun aBlockedSurveyDoesNotCountOrAskForAdvice() = adviceRig {
        question(a, survey)
        look()
        later()
        later()
        assertTrue(a.prompts.isEmpty())
        assertEquals(0, vm.openQuestionCount())
        assertEquals(0, vm.serverWaitingCount(a.server.id))
        assertTrue(vm.visibleInboxQuestions().none { it.source.pane.id == "p1" })
        question(a, cleanupMenu)
        vm.questionsFeed.reread("${a.server.id}|p1")
        look()
        later()
        assertEquals(1, vm.openQuestionCount())
        assertNotNull(entry(a).prompt)
    }

    @Test fun surveyIsNeitherADialogNorAProseQuestion() {
        for (screen in listOf(survey, rows, survey.replace(title, "$title (optional)"), "  $title   1: Bad  2: Fine  3: Good  0: Dismiss",
            survey.replace("1 Bad", "\u001b[1m1 Bad\u001b[0m"))) {
            assertNull(screen, detectPrompt(screen, true, "claude"))
            assertNull(screen, TextQuestion.onScreen(screen, "claude"))
        }
        assertNull(TextQuestion.of(rows, "claude"))
    }

    @Test fun keepTheQuestionAboveTheSurveyAndOtherRatingQuestions() {
        val ask = "Should I water the garden?"
        assertEquals(ask, TextQuestion.onScreen("● $ask\n\n$survey", "claude")?.question)
        for (ordinary in listOf(title, rows.replace("Claude", "the garden"), rows.replace("Dismiss", "Discuss"))) {
            assertEquals(ordinary, withoutClaudeSurvey(ordinary))
        }
        assertNotNull(detectPrompt(survey, true, "other"))
        assertNotNull(detectPrompt("$survey\n\n$cleanupMenu", true, "claude")?.choices?.firstOrNull())
    }
}
