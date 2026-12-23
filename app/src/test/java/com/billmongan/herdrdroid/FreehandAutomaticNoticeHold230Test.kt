package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.VOICE_QUEUED
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.0 (card hd230-freehand-draft, fix round 1): an automatic message on its way holds a new message
 * instead of letting it be typed behind it. Nothing goes while the notice is in the box; the message goes
 * once, by itself, when the box is empty, and the notice is never sent as part of it.
 */
@RunWith(AndroidJUnit4::class)
class FreehandAutomaticNoticeHold230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val empty: String =
        checkNotNull(javaClass.getResource("/captures/hd230-freehand/freehand-empty.ansi")).readText().replace("\r", "")
    private val notice = "[FROM:inbox] inbox: 1. Run the inbox read, act on it, then continue your task."
    private val e = "\u001B"

    /** The empty box with the automatic message typed in it. */
    private fun typed(text: String): String = empty.replace(
        "$e[0m$e[1m$e[38;5;141m› $e[0m$e[38;5;247mAsk anything · / commands · @ files$e[0m",
        "$e[0m$e[1m$e[38;5;141m› $e[0m$text",
    )

    private fun fixture(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("freehand", typed(notice))
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun theUsersMessageWaitsForTheNoticeAndGoesOnceTheBoxIsEmpty() = fixture {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "after the notice")
        drainUntil { vm.pendingSends.any { it.waiting } }
        assertTrue("nothing typed while the notice is on its way: $sent", sent.isEmpty())
        frame = empty
        drainWithTime { sent.isNotEmpty() }
        assertEquals("the notice is not sent, the message is", listOf("prompt:after the notice"), sent)
    }

    @Test fun aVoiceMessageWaitsForTheNoticeAndGoesOnceTheBoxIsEmpty() = fixture {
        acceptAgentPrompt = true
        foreground(true)
        status(Status.IDLE)
        readSelectedPane()
        val target = checkNotNull(vm.voiceTarget())
        assertEquals(VOICE_QUEUED, runBlocking { vm.sendVoiceMessage(target, "after the notice", { true }) })
        assertTrue("nothing typed while the notice is on its way: $sent", sent.isEmpty())
        frame = empty
        // The queued message goes by itself once the box is empty, and the notice is not part of it.
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("prompt:after the notice"), sent)
    }
}
