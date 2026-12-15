package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.7 (omp's audit): a second secret while one is saving is refused for the dialog to show, not dropped. */
@RunWith(AndroidJUnit4::class)
class SecretBusy227Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val claude = Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t-p1", sessionId = "sess-A")

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }

    @Test fun aSecondSecretWhileOneIsSavingIsRefusedNotDropped() {
        state("secretBusy", true)
        val bytes = "fixture-secret-text".toByteArray()
        val target = com.billmongan.herdrdroid.herdr.SecretTarget("fixture-insert", "p1", "Fixture", "Claude", claude, null)
        assertFalse("the dialog stays open", vm.sendSecret(target, null, bytes))
        assertTrue("and the refused copy is zeroed", bytes.all { it == 0.toByte() })
        assertFalse(vm.sendSecretFile(target, null, android.net.Uri.parse("content://fixture/secret")))
    }
}
