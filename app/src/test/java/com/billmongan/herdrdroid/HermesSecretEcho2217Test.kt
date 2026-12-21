package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.hermesTypedTextOf
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17 (the user, 2026-12-08, on 2.2.16: "said a secret delivery could not be confirmed even though it was delivered").
 * Hermes's terminal turns a typed path to an existing file (a Send a secret path) into "[User attached file: <path>]"
 * and logs that, so the phone never found its own message in the log: after ten idle seconds the delivered path was
 * marked "Delivery not confirmed". The fixture is the captured Hermes screen (2026-12-08), with the path redacted.
 */
@RunWith(AndroidJUnit4::class)
class HermesSecretEcho2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-a", name = "FixtureA", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "/fixture/herdr")
    private val hermes = Pane("w1:p9", "w1:t6", "w1", "hermes", Status.IDLE, "Hermes", "/fixture", scrollOffset = 0, terminalId = "t9")
    private val path = "/home/fixture/.herdrdroid/secrets/20260101-000000-0a1b2c3d.txt"
    private val screen = javaClass.classLoader!!.getResource("fixtures/hermes-secret-path-turn.txt")!!.readText()

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun theCapturedScreenShowsThePathAsAnAttachedFile() {
        val echoed = screen.lines().first { it.startsWith("❯ [User attached file: ") }.removePrefix("❯ ")
        assertEquals(path, hermesTypedTextOf(echoed))
    }

    @Test fun anAttachedFileEchoGivesBackWhatWasTyped() {
        assertEquals(path, hermesTypedTextOf("[User attached file: $path]"))
        assertEquals("$path please read it", hermesTypedTextOf("[User attached file: $path]\nplease read it"))
        assertEquals("plain message", hermesTypedTextOf("plain message"))
        assertEquals("[User attached file: broken", hermesTypedTextOf("[User attached file: broken"))
        assertEquals("[User attached image: a.png]", hermesTypedTextOf("[User attached image: a.png]"))
    }

    @Test fun theSecretPathIsFoundInHermessLogSoItIsNotMarkedUnconfirmed() {
        state("current", server)
        state("panes", listOf(hermes))
        state("transcriptItems", listOf(UserItem("u1", "[User attached file: $path]")))
        assertEquals(1, sameTextCount(path))
    }

    /** 2.2.20: two secrets under a long home folder differ only after the first 60 letters and digits. */
    @Test fun twoSecretsUnderALongHomeFolderAreNotTakenForEachOther() {
        fun secret(n: Int) = "Secret file: /home/fixture/accounts/of-a-rather-long-name/.herdrdroid/secrets/20260101-00000$n-0a1b2c3$n.txt"
        state("current", server)
        state("transcriptItems", listOf(UserItem("u1", secret(1))))
        assertEquals(1, sameTextCount(secret(1)))
        assertEquals(0, sameTextCount(secret(2)))
    }

    @Test fun aNormalMessageAfterTheSecretIsStillMatchedExactly() {
        state("current", server)
        state("panes", listOf(hermes))
        state("transcriptItems", listOf(UserItem("u1", "[User attached file: $path]"), UserItem("u2", "It's the code you asked for")))
        assertEquals(1, sameTextCount("It's the code you asked for"))
        assertEquals(0, sameTextCount("something else"))
    }

    private fun sameTextCount(text: String): Int =
        AppViewModel::class.java.getDeclaredMethod("sameTextCount", String::class.java).apply { isAccessible = true }.invoke(vm, text) as Int

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
