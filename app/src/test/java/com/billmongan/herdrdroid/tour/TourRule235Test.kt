package com.billmongan.herdrdroid.tour

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.5: in the tour, as on a phone, background work leaves the main thread, and the effect that waited for it goes on there. */
@RunWith(AndroidJUnit4::class)
class TourRule235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = tourRule()

    @Test fun anEffectComesBackToTheMainThread() {
        var back by mutableStateOf<Thread?>(null)
        val main = Looper.getMainLooper().thread
        val away = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent {
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { away += Thread.currentThread(); delay(50); away += Thread.currentThread() }; back = Thread.currentThread() }
                Text("There")
            } }
            rule.waitUntil(10_000) { back != null }
            assertEquals(main, back)
            assertEquals(2, away.size)
            assertFalse("background work on the main thread", main in away)
        }
    }
}
