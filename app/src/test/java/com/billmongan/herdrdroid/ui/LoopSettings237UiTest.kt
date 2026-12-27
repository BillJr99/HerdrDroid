package com.billmongan.herdrdroid.ui

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.loop
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.Vaults
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.spec.SecretKeySpec

/** 2.3.7: the Loop plugin's page, against the fake plugin program. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1600dp")
class LoopSettings237UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    class FakeKeys : KeyStoreSpi() {
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineContainsAlias(alias: String) = alias in keys
        override fun engineDeleteEntry(alias: String) { keys.remove(alias) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(alias: String) = alias in keys
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String, key: ByteArray?, chain: Array<Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String, cert: Certificate?) = Unit
    }

    private class FakeProvider : Provider("AndroidKeyStore", 1.0, "made up") {
        init { putService(object : Service(this, "KeyStore", "AndroidKeyStore", FakeKeys::class.java.name, null, null) {
            override fun newInstance(constructorParameter: Any?): Any = FakeKeys()
        }) }
    }

    @Before fun store() {
        Security.addProvider(FakeProvider())
        keys.clear()
        keys[Vaults.PW_NEW] = SecretKeySpec(ByteArray(16) { 1.toByte() }, "AES")
        keys[Vaults.CH_NEW] = SecretKeySpec(ByteArray(16) { 2.toByte() }, "AES")
        Vaults.thereForTest = true
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        app.getSharedPreferences("loop", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun close() {
        Security.removeProvider("AndroidKeyStore")
        Vaults.thereForTest = null
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
    }

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        rig.a.plugins.listWorks = true
        rig.a.plugins.links += AppPlugin.LOOP.links.map { it.name }
        rig.a.plugins.herdr[AppPlugin.LOOP.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + AppPlugin.LOOP.home)
        rig.a.plugins.script = { command, body -> when (command) {
            "list" -> JSONObject().put("ok", true).put("loops", JSONArray().put(JSONObject()
                .put("pane", "w1:p1").put("agent", "claude").put("interval", 5).put("rounds", 3)
                .put("rounds_done", 1).put("next_round", System.currentTimeMillis() / 1000 + 300)
                .put("last", JSONObject().put("reason", "sent"))))
            "start" -> JSONObject().put("ok", true).put("loop", JSONObject().put("pane", body.optString("pane")))
            "stop" -> JSONObject().put("ok", true).put("stopped", body.optString("pane"))
            else -> JSONObject().put("ok", false).put("error", JSONObject().put("code", "bad").put("message", "Not in the fake."))
        } }
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.settled(id: String = a.server.id) {
        rule.waitUntil(10_000) {
            rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } }
        }
    }

    @Test fun thePageListsALoopAndStopsIt() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val state = rule.runOnIdle { vm.pluginChecks.state(a.server.id, AppPlugin.LOOP) }
        assertTrue("LOOP state: $state", state is PluginState.Installed)
        rule.waitForIdle()
        rule.onNodeWithTag("loop-row-${a.server.id}-w1:p1").assertExists()
        rule.onNodeWithText("1 of 3 rounds").assertExists()
        rule.onNodeWithTag("loop-stop-${a.server.id}-w1:p1").performClick()
        rule.waitUntil(10_000) { a.plugins.ran.any { "loop.py" in it && it.endsWith(" stop") } }
    }

    @Test fun startingALoopSendsThePromptAndTheToken() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val state = rule.runOnIdle { vm.pluginChecks.state(a.server.id, AppPlugin.LOOP) }
        assertTrue("LOOP state: $state", state is PluginState.Installed)
        rule.waitForIdle()
        rule.onNodeWithTag("loop-pane-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-pane-${a.server.id}-p1").performClick()
        rule.onNodeWithTag("loop-prompt-${a.server.id}").performTextInput("Status?")
        rule.onNodeWithTag("loop-rounds-${a.server.id}").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-summary-${a.server.id}").assertExists()
        rule.onNodeWithTag("loop-start-go-${a.server.id}").performClick()
        rule.waitUntil(10_000) { a.plugins.ran.any { "loop.py" in it && it.endsWith(" start") } }
        val token = a.plugins.uploaded.keys.firstOrNull { it.endsWith("/token") }
        assertTrue("the token file was written: ${a.plugins.uploaded.keys}", token != null)
        assertTrue("the token is 64 hex characters", (a.plugins.uploaded[token]?.size ?: 0) == 64)
    }

    @Test fun aRefusalShowsThePluginsOwnWords() = rig {
        a.plugins.script = { command, _ -> JSONObject().put("ok", false)
            .put("error", JSONObject().put("code", "stop").put("message", "Set rounds or a stop phrase.")) }
        rule.showPluginPages(this, plugin = AppPlugin.LOOP)
        settled()
        val state = rule.runOnIdle { vm.pluginChecks.state(a.server.id, AppPlugin.LOOP) }
        assertTrue("LOOP state: $state", state is PluginState.Installed)
        rule.waitForIdle()
        rule.onNodeWithTag("loop-pane-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-pane-${a.server.id}-p1").performClick()
        rule.onNodeWithTag("loop-prompt-${a.server.id}").performTextInput("Status?")
        rule.onNodeWithTag("loop-rounds-${a.server.id}").performTextInput("3")
        rule.onNodeWithTag("loop-summary-go-${a.server.id}").performClick()
        rule.onNodeWithTag("loop-start-go-${a.server.id}").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.loop.problem(a.server.id) != null } }
        rule.onNodeWithTag("loop-error-${a.server.id}").assertExists()
        assertEquals("Set rounds or a stop phrase.", vm.loop.problem(a.server.id))
    }

    companion object {
        val keys = mutableMapOf<String, Key>()
    }
}
