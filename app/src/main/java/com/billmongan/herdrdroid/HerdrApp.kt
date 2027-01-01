package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.diag.FailureReports
import java.io.File
import java.util.concurrent.Executors
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class HerdrApp : Application() {
    /** 2.2.33: what went wrong, for Report this. One for the whole app, so no other can read files that this one is still changing. */
    internal val reports by lazy {
        FailureReports(File(filesDir, "reports"), Executors.newSingleThreadExecutor { Thread(it, "reports").apply { isDaemon = true } })
    }

    override fun onCreate() {
        super.onCreate()
        com.billmongan.herdrdroid.plugins.ShippedPlugins.read = { runCatching { assets.open("shipped.sha256").use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrDefault("") }
        com.billmongan.herdrdroid.plugins.ShippedPlugins.questionHooks = { assets.open("question_hooks.py").bufferedReader().use { it.readText() } }
        com.billmongan.herdrdroid.plugins.ShippedPlugins.loop = { assets.open("loop-plugin/loop.py").use { it.readBytes() } }
        com.billmongan.herdrdroid.plugins.PluginSpecs.read =
            { key -> runCatching { assets.open("$key-plugin/plugin.toml").use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrNull() }
        // 2.3.5: with the screen off, what was last known of the lock counts no more.
        registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) = com.billmongan.herdrdroid.store.Vaults.away()
        }, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
        com.billmongan.herdrdroid.notify.Reminders.armAll(this)
        com.billmongan.herdrdroid.notify.MorningSummary.arm(this)
        // Android ships a cut-down "BC" provider that lacks the algorithms SSH needs
        // (ed25519, curve25519). Replace it with the full Bouncy Castle provider.
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }
}
