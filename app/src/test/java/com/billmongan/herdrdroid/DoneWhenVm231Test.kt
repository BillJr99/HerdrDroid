package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.1: the criteria of a message are kept once it has arrived, and not before. */
@RunWith(AndroidJUnit4::class)
class DoneWhenVm231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val prefs get() = ApplicationProvider.getApplicationContext<android.app.Application>().getSharedPreferences("done-when", 0)

    @Before fun seal() { DraftSeal.seal = { it.reversedArray() }; DraftSeal.open = { it.reversedArray() }; prefs.edit().clear().commit() }
    @After fun plain() { DraftSeal.seal = { it }; DraftSeal.open = { it } }

    @Test fun aQueuedMessageLeavesItsCriteriaWhenItArrives() {
        val working = checkNotNull(javaClass.getResource("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi")).readText().replace("\r", "")
        val f = SendNowVm227Test.Fixture("claude", working)
        try {
            f.queue("Fix it\n\nDone when:\n1. Tests pass")
            f.drain()
            assertTrue("it waits: ${f.writes}", f.vm.doneWhenOf("p1").isEmpty())
            f.frame = working.replace("esc to interrupt", "")
            f.status(Status.IDLE)
            f.drainUntil { f.vm.doneWhenOf("p1").isNotEmpty() }
            val kept = f.vm.doneWhenOf("p1").single()
            assertEquals(listOf("Tests pass"), kept.criteria.map { it.text })
            assertFalse(kept.criteria.single().late)
            assertEquals("Fix it", kept.about)
            assertFalse("sealed on the phone", prefs.all.values.any { "Tests pass" in String(android.util.Base64.decode(it as String, 0)) })
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
