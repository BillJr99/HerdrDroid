package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import com.billmongan.herdrdroid.store.AppPrefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SavedServerStartup2212Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun savedServer(app: Application) {
        val server = JSONObject()
            .put("id", "fixture").put("name", "Fixture").put("host", "127.0.0.1")
            .put("port", 1).put("user", "fixture").put("biometric", true)
            .put("useKey", true).put("keyKind", "keystore").put("fingerprint", "fixture")
            .put("boardAgentPane", "legacy-board-pane")
        app.getSharedPreferences("servers", Context.MODE_PRIVATE).edit()
            .putString("list", JSONArray().put(server).toString()).commit()
    }

    @Test fun unreadableLastAgentAfterUnlockShowsServersAndPreservesTheSavedRecord() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        savedServer(app)
        app.getSharedPreferences("app", Context.MODE_PRIVATE).edit()
            .putInt("lastAgent", 1).putBoolean("watchOthers", false).commit()
        val vm = AppViewModel(app)
        try {
            vm.onBackground()
            vm.unlocked()
            assertFalse(vm.locked)
            assertEquals(Screen.Servers, vm.screen)
            assertEquals("Could not read the last opened agent. Choose a server to continue.", vm.error)
            assertEquals("fixture", vm.servers.single().id)
            vm.leaveServers()
            assertEquals(Screen.Home, vm.screen)
            vm.goHome()
            assertEquals(Screen.Servers, vm.screen)
            assertEquals(1, app.getSharedPreferences("app", Context.MODE_PRIVATE).getInt("lastAgent", 0))
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun unreadableServerQuotaHasAnEmptyCacheAndPreservesTheSavedValue() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        savedServer(app)
        val storage = app.getSharedPreferences("app", Context.MODE_PRIVATE)
        storage.edit().putInt("quota_fixture", 1).commit()
        val vm = AppViewModel(app)
        try {
            val server = vm.servers.single()
            assertEquals("fixture", server.id)
            assertEquals(emptyMap<String, Any>(), AppPrefs(app).quotas(server.id))
            assertEquals(1, storage.getInt("quota_fixture", 0))
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
