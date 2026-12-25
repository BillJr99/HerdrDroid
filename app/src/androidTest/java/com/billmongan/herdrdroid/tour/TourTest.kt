package com.billmongan.herdrdroid.tour

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.StrictMode
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.MainActivity
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The tour on an emulator, one test for each scene. It runs only with the argument "tour", such as 2/5: the second of five parts (docs/tour.md). */
@RunWith(Parameterized::class)
class TourTest(private val name: String) {
    @get:Rule val rule = if (OLD_RULE) createEmptyComposeRule() else tourRule()

    @Test fun walk() {
        assumeTrue("the tour runs by itself, from tour.yml", name != OFF)
        watchTheNetwork()
        Tour(rule, Emulator, ALL_SCENES.first { it.name == name }).run()
    }

    /** Keeps the way to each network call on the main thread, where a phone refuses it. Here it goes on, so that the walk shows all of them. */
    private fun watchTheNetwork() = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectNetwork().penaltyListener(Runnable::run) { v ->
            File(Emulator.folder.apply { mkdirs() }, "network-on-main.txt").appendText("$name\n${v.stackTraceToString()}\n")
        }.build())
    }

    private object Emulator : Phone {
        private val tests = InstrumentationRegistry.getInstrumentation()
        private val screen = tests.targetContext.resources
        override val size = "${screen.configuration.screenWidthDp}dp"
        override val dark = screen.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        override val font = screen.configuration.fontScale
        override val host = "10.0.2.2"
        override val port = 2222
        /** The build copies this folder from the emulator when the run ends. */
        override val folder = File(checkNotNull(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")) { "no folder for the pictures" })
        override fun picture(to: File) {
            val shot = checkNotNull(tests.uiAutomation.takeScreenshot()) { "no picture" }
            to.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            shot.recycle()
        }
        override fun back(scenario: ActivityScenario<MainActivity>) { tests.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
        override fun end() = android.os.Process.killProcess(android.os.Process.myPid())
    }

    companion object {
        private const val OFF = "not asked for"
        /** "old" walks one scene with the usual test rule, to compare. */
        private val OLD_RULE get() = InstrumentationRegistry.getArguments().getString("tour") == "old"
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun scenes(): List<String> {
            if (OLD_RULE) return listOf("chat")
            val (at, of) = InstrumentationRegistry.getArguments().getString("tour")?.split("/")?.map(String::toInt) ?: return listOf(OFF)
            return ALL_SCENES.map { it.name }.filterIndexed { i, _ -> i % of == at - 1 }
        }
    }
}
