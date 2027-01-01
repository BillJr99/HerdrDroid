package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.0: the Usage screen is about every saved server, so its title names none of them. */
@RunWith(AndroidJUnit4::class)
class UsageScreen230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "hd230-usage", name = "Usage Box", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")

    @After fun tearDown() { vm.clearForTest() }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    @Test fun theTitleIsJustUsage() {
        state("current", server)
        state("link", Link.CONNECTED)
        val now = java.time.ZonedDateTime.now()
        val week = QuotaItem("Week", 55.0, now.plusDays(2).toInstant().toString())
        state("quotas", mapOf("claude" to QuotaReading(now.toInstant().toEpochMilli(), listOf(week))))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Usage").assertExists()
        rule.onNodeWithText("Usage · Usage Box").assertDoesNotExist()
    }

    @Test fun theEmptyTextNamesNoServer() {
        state("current", server)
        state("link", Link.CONNECTED)
        state("quotas", emptyMap<String, com.billmongan.herdrdroid.herdr.QuotaReading>())
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("No usage read yet. Readings appear here as the app checks each agent.").assertExists()
        rule.onNodeWithText("No usage read on this server yet. Readings appear here as the app checks each agent.").assertDoesNotExist()
    }
}
