package com.billmongan.herdrdroid

import android.app.Application
import android.app.NotificationManager
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LimitPeriod
import com.billmongan.herdrdroid.herdr.LimitTarget
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.ManualLimit
import com.billmongan.herdrdroid.herdr.ModelPrice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UseSettings
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.1: the read of OpenCode's use from the view model down to the command, with a server's answers made up here. */
@RunWith(AndroidJUnit4::class)
class OpenCodeUseRead231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val server = Server(id = "hd231-read", name = "Read Box", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
    private val pane = Pane("p1", "t1", "w1", "opencode", Status.IDLE, "", "/work/it's")
    private val limit = ManualLimit("l1", LimitTarget("", "acme"), 100.0, LimitUnit.TOKENS, 24, LimitPeriod.HOURS)
    private val sent = mutableListOf<Pair<String, ByteArray>>()
    private var reportGate: CompletableDeferred<Unit>? = null
    private var reply = ExecResult(0, "", "")

    private val h = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, object : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult { sent += command to input; return reply }
        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int = 0
        override suspend fun bulk(command: String) = ExecResult(1, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            reportGate?.await()
            return ExecResult(1, "", "")
        }
    })

    @After fun tearDown() { AppPrefs(app).forgetQuotas(server.id); AppPrefs(app).saveUseSettings(server.id, null); vm.clearForTest() }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }

    private fun answer(tokens: Int) {
        val row = """["","acme","m-1",0,1,$tokens,0,0,0,0,0,1]"""
        reply = ExecResult(0, """{"v":1,"stores":1,"unread":[],"panes":{"p1":["","acme","m-1"]},"windows":{"24h":[$row],"l1":[$row]},"series":[],"cut":false,"providers":[["","acme",5,0]]}""", "")
    }

    private fun read(panes: List<Pane> = listOf(pane)) = runBlocking { vm.readOpenCodeUse(server.id, h, panes) }

    private fun ready() { state("servers", listOf(server)); state("current", server); state("showQuotas", true); state("panes", listOf(pane)) }

    @Test fun deletingOneServerClearsOnlyItsLimitsAndPricesEvenAfterReopening() {
        val other = server.copy(id = "hd231-remove")
        val price = ModelPrice("", "acme", "m-1", 2.0, 10.0, 0.5, 4.0)
        val keep = UseSettings(listOf(limit), listOf(price))
        val remove = UseSettings(listOf(limit.copy(amount = 200.0)), listOf(price.copy(input = 3.0)))
        state("servers", listOf(server, other))
        try {
            vm.openCodeUsage.save(server.id, keep)
            vm.openCodeUsage.save(other.id, remove)
            assertEquals(remove, AppPrefs(app).useSettings(other.id))
            vm.deleteServer(other)
            assertEquals(UseSettings(), vm.openCodeUsage.settings(other.id))
            assertEquals(keep, vm.openCodeUsage.settings(server.id))
            val reopened = OpenCodeUsage(AppPrefs(app))
            assertEquals(UseSettings(), reopened.settings(other.id))
            assertEquals(keep, reopened.settings(server.id))
        } finally {
            AppPrefs(app).saveUseSettings(other.id, null)
        }
    }

    @Test fun anotherServersUsageArrivesWhileItsReportIsPending() = runBlocking {
        ready()
        val other = server.copy(id = "other", sameAccountsAs = server.id)
        state("servers", listOf(server, other))
        state("current", other)
        vm.openCodeUsage.save(server.id, UseSettings(listOf(limit)))
        answer(70)
        val gate = CompletableDeferred<Unit>()
        reportGate = gate
        val reading = launch { vm.readServerQuotas(server, h, listOf(pane)) }
        try {
            yield()
            yield()
            assertTrue(!reading.isCompleted)
            assertEquals(1, sent.size)
            assertTrue(vm.openCodeUsage.of(server.id) != null)
        } finally {
            gate.complete(Unit)
        }
        reading.join()
        assertEquals(1, sent.size)
    }

    @Test fun theProgramGoesOverStdinAndThePaneShowsTheLimit() {
        ready()
        vm.openCodeUsage.save(server.id, UseSettings(listOf(limit)))
        answer(70)
        read()
        val (command, program) = sent.single()
        assertTrue(command, " -I - '" in command && "it'\"'\"'s" in command)
        assertTrue("def main" in program.decodeToString())
        assertEquals(70.0, vm.quotaFor(pane)!!.items.single().usedPercent, 0.0)
        read()
        assertEquals("not again within five minutes", 1, sent.size)
    }

    @Test fun crossingALimitWarnsOnce() {
        ready()
        state("alertUsage", true)
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val notices = shadowOf(app.getSystemService(NotificationManager::class.java))
        fun again(tokens: Int) { vm.openCodeUsage.save(server.id, UseSettings(listOf(limit))); answer(tokens); Thread.sleep(3); read() }
        again(70)
        val before = notices.size()
        again(85)
        assertEquals(before + 1, notices.size())
        again(86)
        assertEquals(before + 1, notices.size())
    }

    @Test fun noAnswerIsNoZero() {
        ready()
        vm.openCodeUsage.save(server.id, UseSettings(listOf(limit)))
        reply = ExecResult(127, "", "python3: not found")
        read()
        assertNull(vm.quotaFor(pane))
        assertTrue(server.id in vm.openCodeUsage.failed)
    }

    @Test fun aServerWithoutOpenCodeIsNotAsked() {
        ready()
        read(listOf(pane.copy(agent = "claude")))
        assertTrue(sent.isEmpty())
    }
}
