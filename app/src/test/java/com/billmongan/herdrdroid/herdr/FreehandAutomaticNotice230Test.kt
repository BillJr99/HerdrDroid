package com.billmongan.herdrdroid.herdr

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.0 (card hd230-freehand-draft): an automatic message the app typed itself, whose whole text starts
 * with "[FROM:" (one tag, then "]" and a space), is on its way. For the first 20 seconds after the app
 * first saw that exact text in that pane it is not a draft at all; after that it is, and the card says
 * an automatic message is still in the box. Any other text, or a tag in the middle, is an ordinary draft.
 */
class FreehandAutomaticNotice230Test {
    private val empty: String =
        checkNotNull(javaClass.getResource("/captures/hd230-freehand/freehand-empty.ansi")).readText().replace("\r", "")
    private val notice = "[FROM:inbox] inbox: 1. Run the inbox read, act on it, then continue your task."

    /** The empty box with [text] typed in it, as the app would have typed the automatic message. */
    private fun typed(text: String): String = empty.replace(
        "\u001B[0m\u001B[1m\u001B[38;5;141m› \u001B[0m\u001B[38;5;247mAsk anything · / commands · @ files\u001B[0m",
        "\u001B[0m\u001B[1m\u001B[38;5;141m› \u001B[0m$text",
    )

    /** A test clock, so the 20 seconds pass without sleeping. */
    private var now = 1_000_000L

    @After
    fun restoreClock() {
        automaticNoticeClock = { System.currentTimeMillis() }
        automaticNoticeReset()
    }

    @Test
    fun aFreshNoticeIsNotADraft() {
        automaticNoticeClock = { now }
        assertNull(paneDraftOf(typed(notice), "freehand"))
        assertEquals(notice, automaticNoticeIn(typed(notice), "freehand"))
        assertTrue("the notice is on its way", automaticNoticeWaiting(notice))
    }

    @Test
    fun theSameNoticeAfterTheWindowIsADraftThatSaysSo() {
        automaticNoticeClock = { now }
        assertNull(paneDraftOf(typed(notice), "freehand"))
        now += AUTOMATIC_NOTICE_MS + 1
        val draft = paneDraftOf(typed(notice), "freehand")
        assertNotNull(draft)
        assertTrue("the card says an automatic message is still in the box", draft!!.automaticNotice)
        assertFalse("the window has passed", automaticNoticeWaiting(notice))
    }

    @Test
    fun theUsersOwnTextIsAnOrdinaryDraftAtOnce() {
        automaticNoticeClock = { now }
        val draft = paneDraftOf(typed("check the build"), "freehand")
        assertNotNull(draft)
        assertFalse(draft!!.automaticNotice)
    }

    @Test
    fun aTagInsideTheTextIsAnOrdinaryDraftAtOnce() {
        automaticNoticeClock = { now }
        val draft = paneDraftOf(typed("hello [FROM:inbox] there"), "freehand")
        assertNotNull(draft)
        assertFalse(draft!!.automaticNotice)
    }

    @Test
    fun theEmptyBoxIsNotADraft() {
        automaticNoticeClock = { now }
        assertNull(paneDraftOf(empty, "freehand"))
    }

    @Test
    fun aChangeFromTheNoticeToYourOwnTextIsAnOrdinaryDraftAtOnce() {
        automaticNoticeClock = { now }
        assertNull(paneDraftOf(typed(notice), "freehand"))
        val draft = paneDraftOf(typed("check the build"), "freehand")
        assertNotNull(draft)
        assertFalse(draft!!.automaticNotice)
    }
}
