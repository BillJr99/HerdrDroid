package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.*
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseDashboard2310UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun dashboardOpensEvenWithoutABoard() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            vm.drawerOpen = true
            rule.setContent { SessionDrawer(vm) }
            rule.onNodeWithTag("session-drawer-list").performScrollToKey("link-Release dashboard")
            rule.onNodeWithText("Release dashboard").assertIsDisplayed().performClick()
            rule.runOnIdle {
                assertFalse(vm.drawerOpen)
                org.junit.Assert.assertEquals("ReleaseDashboard", vm.screen.javaClass.simpleName)
            }
        } finally {
            vm.clearForTest()
        }
    }
}
