package com.billmongan.herdrdroid.tour

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import com.billmongan.herdrdroid.store.PasswordVault
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** The app beside the made-up computer in real time, with no test clock that decides when a frame is drawn. */
abstract class RealTime {
    protected val tests = InstrumentationRegistry.getInstrumentation()
    protected val app = tests.targetContext.applicationContext as android.app.Application
    protected lateinit var vm: AppViewModel
    protected val folder by lazy { File(checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir"))).apply { mkdirs() } }
    protected val server by lazy { Server(id = HARBOR, name = "Harbor", host = HOST, port = PORT, user = HARBOR, herdrPath = "herdr", fingerprint = seen, passwordCipher = "made up") }

    private fun ssh(seen: String?) = HerdrSsh(HOST, PORT, HARBOR, Credentials(null, PASSWORD), seen, { null })
    private val seen by lazy {
        runBlocking {
            val first = ssh(null)
            try { first.exec("true"); error("no question about a new host key") } catch (e: UnconfirmedHostKey) { e.fingerprint } finally { first.close() }
        }
    }

    protected fun until(what: String, test: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 60_000
        var ok = false
        while (!ok) {
            tests.runOnMainSync { ok = test() }
            check(ok || SystemClock.uptimeMillis() < end) { "$what did not come" }
            Thread.sleep(100)
        }
    }

    /** Gives Harbor [state], opens the app on it and runs [test]. */
    protected fun connected(state: JSONObject, saved: Server = server, test: () -> Unit) {
        runBlocking { ssh(seen).let { s -> try { check(s.execInput("herdr reset", state.toString().toByteArray(), 60).exit == 0) } finally { s.close() } } }
        app.getSharedPreferences("servers", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putBoolean("dailyCheck", false).commit()
        ServerStore(app).save(saved)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
            tests.runOnMainSync { vm.openPassword = { PASSWORD }; vm.reloadServers(); vm.connect(saved, PASSWORD, remember = false, openAgent = true) }
            until("the connection") { !vm.connecting && vm.link == Link.CONNECTED }
            test()
        }
    }

    /** Use the emulator's key store when the test exercises migration of a saved password. */
    protected fun sealedServer() = server.copy(passwordCipher = PasswordVault.encrypt(PASSWORD))

    protected fun checkSavedPassword() {
        val saved = checkNotNull(ServerStore(app).get(server.id)?.passwordCipher)
        check(PasswordVault.decrypt(saved) == PASSWORD) { "The saved password changed during migration" }
    }

    private companion object {
        const val HOST = "10.0.2.2"
        const val PORT = 2222
        const val PASSWORD = "made-up"
    }
}
