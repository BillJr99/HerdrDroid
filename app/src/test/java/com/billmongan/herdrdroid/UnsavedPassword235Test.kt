package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.store.PasswordVault
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.5: a phone without a working key store did not sign in at all. Robolectric is such a phone. */
@RunWith(AndroidJUnit4::class)
class UnsavedPassword235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun aPasswordThatCannotBeEncryptedIsWrittenNowhere() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val word = "made-up-4711"
        assertTrue("this phone can't encrypt", runCatching { PasswordVault.encrypt(word) }.isFailure)
        val vm = AppViewModel(app)
        try {
            val server = Server(id = "far", name = "Far", host = "127.0.0.1", port = 3, user = "demo", herdrPath = "herdr")
            val saved = runBlocking { vm.withPassword(server, word) }
            assertEquals("signs in with the server as it was", server, saved)
            ServerStore(app).save(saved)
            assertTrue(vm.notice.orEmpty().contains("couldn't save the password") || vm.toast.orEmpty().contains("couldn't save the password"))
            assertFalse("in a note", word in vm.notice.orEmpty() + vm.toast.orEmpty() + vm.error.orEmpty())
            assertFalse("in the log, which reports are made of", word in DiagLog.text())
            val files = checkNotNull(app.dataDir).walkTopDown().filter { it.isFile }.toList()
            assertEquals("on the disk", emptyList<String>(), files.filter { word in it.readText(Charsets.ISO_8859_1) }.map { it.name })
        } finally { vm.clearForTest() }
    }
}
