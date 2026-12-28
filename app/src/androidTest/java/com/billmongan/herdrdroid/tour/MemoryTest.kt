package com.billmongan.herdrdroid.tour

import android.os.Debug
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.questions.CodeState
import com.billmongan.herdrdroid.questions.CodeStep
import com.billmongan.herdrdroid.ui.showPlugin
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Whether the setup of an approval code comes to rest on a phone. Robolectric runs out of memory with a text field in some
 * dialogs, so this opens the dialog of the real app at two widths and two letter sizes, leaves it open for a minute, and
 * then opens it [TIMES] times. memory.txt has the memory in use after each step, and the frames that were drawn. It runs
 * only with the argument "tour" set to "memory-1" or "memory-2", one width each: 320 dp, then 360 dp, with every
 * measurement whole in both (docs/tour.md).
 */
@RunWith(AndroidJUnit4::class)
class MemoryTest : RealTime() {
    private class Use(val java: Long, val native: Long)

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(tests.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun use(): Use {
        repeat(3) { Runtime.getRuntime().gc(); System.runFinalization(); Thread.sleep(200) }
        return Use(Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1024, Debug.getNativeHeapAllocatedSize() / 1024)
    }

    private fun frames() = Regex("Total frames rendered: (\\d+)").find(shell("dumpsys gfxinfo ${app.packageName}"))?.groupValues?.get(1)?.toInt() ?: -1

    /** Opens the setup as far as its text field. The phone's own lock is not tested here. */
    private fun open() {
        until("the plugin's answer") { vm.waiting.code.status[server.id]?.state == CodeState.NONE }
        tests.runOnMainSync { vm.waiting.code.begin(server); vm.waiting.code.create() }
        until("the key") { vm.waiting.code.setup?.step == CodeStep.KEY }
    }

    private fun close() { tests.runOnMainSync { vm.waiting.code.close() }; Thread.sleep(700) }

    @Test fun theSetupOfACodeRests() {
        val tour = InstrumentationRegistry.getArguments().getString("tour") ?: ""
        assumeTrue("the memory is measured by itself, from tour.yml", tour.startsWith("memory"))
        val part = tour.substringAfter('-').toInt()
        val lines = File(folder, "memory.txt").apply { delete() }
        val grew = mutableListOf<String>()
        try {
            for ((dp, density) in listOf(320 to 320, 360 to 284)) for (font in listOf("1.0", "2.0")) {
                if (dp != (if (part == 1) 320 else 360)) continue
                shell("wm density $density"); shell("settings put system font_scale $font"); Thread.sleep(3_000)
                connected(scene(pane("w1:p1", "website", chat = listOf(user("Get the release ready."), says("It is ready."))), run = listOf(WITH_CODE))) {
                    fun note(at: String): Use = use().also {
                        val line = JSONObject().put("width", dp).put("letters", font).put("at", at).put("java KB", it.java).put("native KB", it.native).put("frames", frames())
                        lines.appendText("$line\n"); println("MEMORY $line")
                    }
                    fun compare(what: String, a: Use, b: Use) {
                        if (b.java - a.java > MOST_KB || b.native - a.native > MOST_KB) grew += "$dp dp, letters $font, $what: java ${a.java} to ${b.java} KB, native ${a.native} to ${b.native} KB"
                    }
                    tests.runOnMainSync { vm.showPlugin(AppPlugin.APPROVAL_CODE) }
                    until("the plugin's answer") { vm.waiting.code.status[server.id]?.state == CodeState.NONE }
                    Thread.sleep(3_000); note("before")
                    open()
                    Thread.sleep(5_000); val early = note("open 5 s")
                    Thread.sleep(25_000); note("open 30 s")
                    Thread.sleep(30_000); compare("open for a minute", early, note("open 60 s"))
                    close()
                    var fifth: Use? = null
                    for (n in 1..TIMES) {
                        open(); Thread.sleep(700); close()
                        // The steps between show whether what is taken levels off.
                        when (n) {
                            5 -> fifth = note("closed 5 times")
                            20, 40 -> note("closed $n times")
                            TIMES -> compare("opened $TIMES times", checkNotNull(fifth), note("closed $TIMES times"))
                        }
                    }
                }
            }
        } finally { shell("settings put system font_scale 1.0"); shell("wm density 249") }
        assertTrue(grew.joinToString("\n"), grew.isEmpty())
    }

    private companion object {
        const val TIMES = 60
        /** More than a garbage collection leaves by chance, and far less than a dialog that never rests takes in a minute. */
        const val MOST_KB = 6_000
    }
}
