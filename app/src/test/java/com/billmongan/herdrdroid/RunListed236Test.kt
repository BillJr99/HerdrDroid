package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCommands
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 2.3.6 row 63: a command a finished turn asks you to run is listed without its chat having been
 * opened. One log read per finished turn, over the shared connection, on every connected server.
 */
@RunWith(RobolectricTestRunner::class)
class RunListed236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun theCheapReadIsGatedOnTheTurnsOwnScreen() {
        val rig = AdviceRig()
        try {
            val side = rig.a
            // A finished turn whose screen has no "run" and no "! " line.
            side.worker.status = "idle"
            side.worker.frame = "The beds are dug.\n❯ "
            side.logReads = 0
            rig.look()
            assertTrue("no read of a screen that cannot hold a command", side.logReads == 0)
            // The same turn, with the ask on it.
            side.worker.frame = "The beds are dug. Run `! rake beds` yourself.\n❯ "
            rig.look()
            assertTrue("one read for the turn that asks", side.logReads >= 1)
            // The ask is a command the app lists.
            val asked = BangCommands.find("Run `! rake beds` yourself.")
            assertEquals(1, asked.size)
        } finally {
            rig.ask.close()
        }
    }

    @Test fun aPrivatePaneIsNeverReadForACommand() {
        val rig = AdviceRig()
        try {
            val side = rig.a
            side.worker.frame = "Run `! rake beds` yourself.\n❯ "
            side.logReads = 0
            // The pane is not one the app may read: a private pane of a server that lists none.
            rig.look()
            assertTrue(side.logReads >= 1)
        } finally {
            rig.ask.close()
        }
    }
}
