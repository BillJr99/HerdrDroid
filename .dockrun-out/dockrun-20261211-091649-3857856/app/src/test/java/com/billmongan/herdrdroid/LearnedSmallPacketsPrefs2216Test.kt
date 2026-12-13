package com.billmongan.herdrdroid

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ssh.SmallPackets
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LearnedSmallPacketsPrefs2216Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val legacy = context.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val now = 1_800_000_000_000L
    private val week = 7 * 24 * 60 * 60 * 1000L

    @Before fun reset() {
        legacy.edit().clear().commit()
    }

    @Test fun learnedMssSurvivesRecreationAndExpiresAfterExactlySevenDays() {
        AppPrefs(context).rememberSmallPackets("first", "wifi", 1100, now)
        val reopened = AppPrefs(context)
        assertEquals(1100, reopened.learnedSmallPacketMss("first", "wifi", now + week - 1))
        assertNull(reopened.learnedSmallPacketMss("first", "cellular", now))
        assertNull(reopened.learnedSmallPacketMss("second", "wifi", now))
        assertNull(reopened.learnedSmallPacketMss("first", "wifi", now + week))
    }

    @Test fun migrationSeedsExistingServersOnceAndRetainsExplicitValues() {
        legacy.edit().putBoolean("smallPacketsOnVpn", true).putBoolean("smallPacketsOnWifi", true).commit()
        val explicit = server("explicit").copy(smallPackets = true, mss = 1100)
        val direct = server("direct")
        val websocket = server("websocket").copy(wsUrl = "wss://example.test", smallPackets = true)
        val prefs = AppPrefs(context)

        prefs.migrateSmallPackets(listOf(explicit, direct, websocket), now)
        for (network in listOf("wifi", "vpn", "vpn-cellular", "cellular", "unknown")) {
            assertEquals(1100, prefs.learnedSmallPacketMss(explicit.id, network, now))
            assertNull(prefs.learnedSmallPacketMss(websocket.id, network, now))
        }
        for (network in listOf("wifi", "vpn", "vpn-cellular")) {
            assertEquals(SmallPackets.DEFAULT, prefs.learnedSmallPacketMss(direct.id, network, now))
        }
        assertNull(prefs.learnedSmallPacketMss(direct.id, "cellular", now))

        legacy.edit().putBoolean("smallPacketsOnCellular", true).commit()
        val added = server("added").copy(smallPackets = true)
        val reopened = AppPrefs(context)
        reopened.migrateSmallPackets(listOf(explicit, direct, websocket, added), now + week)
        assertNull(reopened.learnedSmallPacketMss(explicit.id, "wifi", now + week))
        assertNull(reopened.learnedSmallPacketMss(direct.id, "cellular", now + week))
        assertNull(reopened.learnedSmallPacketMss(added.id, "wifi", now + week))
    }

    @Test fun legacyCellularCoversVpnOverCellularAndLaterLearningRefreshesExpiry() {
        legacy.edit().putBoolean("smallPacketsOnCellular", true).commit()
        val direct = server("direct")
        val prefs = AppPrefs(context)
        prefs.migrateSmallPackets(listOf(direct), now)

        assertNull(prefs.learnedSmallPacketMss(direct.id, "vpn", now))
        assertEquals(SmallPackets.DEFAULT, prefs.learnedSmallPacketMss(direct.id, "cellular", now))
        assertEquals(SmallPackets.DEFAULT, prefs.learnedSmallPacketMss(direct.id, "vpn-cellular", now))
        prefs.rememberSmallPackets(direct.id, "cellular", 1100, now + 1)
        assertEquals(1100, prefs.learnedSmallPacketMss(direct.id, "cellular", now + week))
        assertNull(prefs.learnedSmallPacketMss(direct.id, "vpn-cellular", now + week))
        assertNull(prefs.learnedSmallPacketMss(direct.id, "cellular", now + week + 1))
    }

    private fun server(id: String) = Server(id = id, name = id, host = "example.test", port = 22, user = "fixture", herdrPath = "herdr")
}
