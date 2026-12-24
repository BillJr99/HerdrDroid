package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** 2.3.2: the newest toast shows at once, and the note it replaced still gets its own full turn rather than being lost. */
@RunWith(AndroidJUnit4::class)
class ToastOrderTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())

    @After fun close() = vm.clearForTest()

    @Test fun theNewestShowsAtOnceAndTheReplacedOneWaitsForItsTurn() {
        vm.warn("first note", null, null)
        assertEquals("first note", vm.toast)
        vm.warn("second note", null, null)
        assertEquals("second note", vm.toast)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals("the replaced note still gets its turn", "first note", vm.toast)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertNull("then it goes by itself", vm.toast)
    }
}
