package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.OmpAskWhole
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: the card of a captured Oh My Pi question while only a part of it is known. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class TallAskPart2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun fresh() { OmpAskWhole.clear(); PromptMemo.clear() }

    @Test fun theRowsThatShowAreReadNotTappedAndAnAnswerCanBeTyped() {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2233-tall/omp/visible.txt")).readText()
        val p = checkNotNull(detectPrompt(raw, blocked = true, agent = "omp"))
        val reading = mutableStateOf(true)
        val tapped = mutableListOf<String>()
        val typed = mutableListOf<String>()
        rule.setContent {
            PromptCard(p, "Oh My Pi", onChoice = { tapped += it.label }, onKey = { tapped += it }, onTypeAnswer = {},
                onTypedChoice = { typed += it.keys }, scanningTallAsk = reading.value)
        }
        rule.onNodeWithText("Reading the other choices\u2026").assertExists()
        rule.onNodeWithTag("card-type-answer").assertIsNotEnabled()
        rule.onNodeWithText("C3f \"Packet\"", substring = true).performClick()
        reading.value = false
        rule.waitForIdle()
        rule.onNodeWithText("Part of the question is not on screen.", substring = true).assertExists()
        rule.onNodeWithTag("card-type-answer").assertIsEnabled().performClick()
        assertEquals(listOf(OmpAsk.OTHER_UNREAD), typed)
        assertTrue("nothing else was tapped: $tapped", tapped.isEmpty())
    }
}
