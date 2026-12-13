package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.NetworkWatch
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.ssh.MssChoice
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Learned connections and the session fallback. */
@RunWith(AndroidJUnit4::class)
class VpnSmallPacketsVm227Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vms = mutableListOf<AppViewModel>()
    private val a = Server(id = "fixture-vpn-a", name = "FixtureA", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private var now = 10_000L

    private fun newVm() = AppViewModel(app).also { vms += it }

    @After fun close() {
        vms.forEach { it.clearForTest() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun signedIn(vm: AppViewModel, ssh: HerdrSsh) {
        vm.saveServer(a)
        state(vm, "current", a)
        field("ssh").set(vm, ssh)
        vm.smallPacketClock = { now }
        // The production rule at sign-in (AppViewModel's arm call).
        vm.smallPacketFallback.arm(a.id, !ssh.overWebSocket && ssh.activeMss == null && ssh.lastMssChoice?.mss == null, now, NetworkWatch.changes)
    }

    @Test fun aLearnedVpnConnectionDoesNotFallBackAgain() {
        val vm = newVm()
        DiagLog.clear()
        val ssh = HerdrSsh(a.host, a.port, a.user, Credentials(null, null), null, { null },
            networkType = { "vpn" }, overCellular = { false }, learnedMss = { 1200 })
        signedIn(vm, ssh)
        assertEquals(MssChoice(1200, MssChoice.LEARNED, "vpn"), ssh.mssChoice())
        assertFalse(vm.maybeSmallPacketFallback(LinkDown(java.io.IOException("stall")), ssh))
        vm.smallPacketFallback.arm(a.id, true, now, NetworkWatch.changes)
        assertFalse(vm.maybeSmallPacketFallback(LinkDown(java.io.IOException("stall")), ssh))
        assertTrue(DiagLog.text().contains("fallback=skipped reason=learned trigger=link-drop"))
    }

    @Test fun offAVpnTheFallbackIsUnchanged() {
        val vm = newVm()
        val ssh = HerdrSsh(a.host, a.port, a.user, Credentials(null, null), null, { null }, networkType = { "wifi" })
        signedIn(vm, ssh)
        now += 5_000
        assertTrue(vm.maybeSmallPacketFallback(LinkDown(java.io.IOException("stall")), ssh))
        assertEquals(MssChoice.FALLBACK, ssh.mssChoice().reason)
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }
}
