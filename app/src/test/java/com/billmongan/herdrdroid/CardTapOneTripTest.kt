package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6 wanted item 2, the one the user feels most: one round trip for the normal answer.
 *
 * The card holds the proof of what was on screen, so a tap sends with that guard instead of reading again;
 * the computer still runs its own check inside the same command, so a dialog that moved since is refused.
 */
@RunWith(AndroidJUnit4::class)
class CardTapOneTripTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val frame = "screens/omp/sim/question.ansi"

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { path }.readText()

    @Test fun aTapOnAStandingCardSendsInTwoRoundTripsOrFewer() {
        val rig = CardLatency230Test.LatencyRig("omp", res(frame), 150)
        try {
            rig.screenToCard()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val row = rig.tap()
            assertTrue("the answer took ${row.roundTrips} round trips, target 2 (diag: ${rig.tapDiag})",
                row.roundTrips <= 2)
        } finally {
            rig.close()
        }
    }
}
