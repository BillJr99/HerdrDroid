package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.2.12: a failing fleet seen-callback or alert publication is contained; the app's scope survives. */
@RunWith(RobolectricTestRunner::class)
class FleetAlertGuards2212Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun state() = FleetState(
        Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "herdr"),
        emptyList(), null, 0L)

    @Test fun throwingSeenCallbackIsContainedAndLaterCallbacksStillRun() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        try {
            var calls = 0
            var later = 0
            val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {
                calls++
                if (calls == 1) throw IllegalStateException("board discovery blew up")
                later++
            })
            val job = vm.viewModelScope.launch { fleet.deliverSeen(state()); fleet.deliverSeen(state()) }
            runBlocking { job.join() }
            assertEquals(2, calls)
            assertEquals(1, later)
            assertTrue(vm.viewModelScope.isActive)
            assertFalse(job.isCancelled)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun throwingAlertPublicationIsContainedAndLaterWorkStillRuns() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        try {
            var after = 0
            val job = vm.viewModelScope.launch {
                vm.guardAlertJob("test alert") { throw IllegalStateException("alert blew up") }
                after++
            }
            runBlocking { job.join() }
            assertEquals(1, after)
            assertTrue(vm.viewModelScope.isActive)
            assertFalse(job.isCancelled)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun notificationConstructionFailureReturnsFalseInsteadOfThrowing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val broken = object : ContextWrapper(app) {
            override fun checkPermission(permission: String, pid: Int, uid: Int) = PackageManager.PERMISSION_GRANTED
            override fun checkSelfPermission(permission: String) = PackageManager.PERMISSION_GRANTED
            override fun getPackageName(): String = throw IllegalStateException("context is going away")
        }
        assertFalse(Notify.hermesPrompt(broken as Context, "key", "text"))
    }
}
