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

    /**
     * hd2222-model-label: the 2.5 pane's Agents row names its concrete version, while the
     * panes whose footers carry only the alias keep the alias as the unknown version.
     */
    @Test fun drawerDistinguishesLongCatConcreteFromAlias() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val server = Server(name = "Sample", host = "example.invalid", port = 22, user = "editor", herdrPath = "herdr")
            val free = Pane("w2:p1", "w2:t1", "w2", "freehand", Status.UNKNOWN, "freehand", "/home/user/work/freehand")
            val oc = Pane("w2:p2", "w2:t2", "w2", "opencode", Status.UNKNOWN, "opencode", "/home/user/work/oc")
            record(vm, server.id, free, "  longcat__LongCat-2.5 · high   ? for shortcuts", 1L)
            record(vm, server.id, oc, "  ┃  Build · llmproxy LongCat llmproxy (local)", 2L)
            assertEquals("LongCat-2.5 · high", vm.modelFor(server.id, free.id))
            assertEquals("llmproxy LongCat llmproxy (local)", vm.modelFor(server.id, oc.id))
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
