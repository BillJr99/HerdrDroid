package com.billmongan.herdrdroid.herdr

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The drawer's model line comes from the same footer read startupQuotasRun uses. */
@RunWith(AndroidJUnit4::class)
class FreehandDrawerModel2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun drawerModelComesFromTheFooter() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val server = Server(name = "Sample", host = "example.invalid", port = 22, user = "editor", herdrPath = "herdr")
            val pane = Pane("w2:p1", "w2:t1", "w2", "freehand", Status.UNKNOWN, "freehand", "/home/user/work/freehand")
            record(vm, server.id, pane, "  llmproxy/longcat · high   ? for shortcuts", 1L)
            assertEquals("llmproxy/longcat · high", vm.modelFor(server.id, pane.id))
        } finally {
            vm.clearForTest()
        }
    }

    private fun record(vm: AppViewModel, serverId: String, pane: Pane, screen: String, sequence: Long) {
        val m = AppViewModel::class.java.getDeclaredMethod("recordModelFooter", String::class.java, Pane::class.java,
            String::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
        m.invoke(vm, serverId, pane, screen, sequence)
    }
}
