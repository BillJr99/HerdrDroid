package com.billmongan.herdrdroid.tour

import android.os.Looper
import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import java.lang.reflect.Modifier
import java.time.Duration
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The tour in other sizes, letter sizes and themes, without an emulator. It runs only with TOUR in the environment, such as 2/5:
 * the second of five parts, each of about the same time (docs/tour.md).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TourSizesTest(private val name: String, private val look: Look?) {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = tourRule()

    @Test fun walk() {
        assumeTrue("the tour runs by itself, from tour.yml", look != null)
        forgetTheApp()
        RuntimeEnvironment.setQualifiers(look!!.qualifiers)
        RuntimeEnvironment.setFontScale(look.font)
        Tour(rule, Desk(look), ALL_SCENES.first { it.name == name }).run()
    }

    /** The view model factory keeps the first application of the process. A later walk would open the servers of an earlier one. */
    private fun forgetTheApp() {
        val factory = ViewModelProvider.AndroidViewModelFactory::class.java
        factory.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == factory }.apply { isAccessible = true }.set(null, null)
    }

    class Look(val size: String, val qualifiers: String, val dark: Boolean = false, val font: Float = 1f) {
        override fun toString() = "$size${if (dark) " dark" else ""} $font"
    }

    private class Desk(look: Look) : Phone {
        override val robolectric = true
        override val size = look.size
        override val dark = look.dark
        override val font = look.font
        override val host = "127.0.0.1"
        override val port = 2222
        override val folder = File("build/outputs/tour")
        @OptIn(ExperimentalRoborazziApi::class)
        override fun picture(to: File) = captureScreenRoboImage(to.path, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        override fun back(scenario: ActivityScenario<MainActivity>) {
            // A menu is a window without a dialog: it closes by the Back key itself.
            val top = WindowInspector.getGlobalWindowViews().last()
            if (top.javaClass.simpleName == "PopupLayout") {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) top.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
                return
            }
            val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
            @Suppress("DEPRECATION")
            if (dialog != null) dialog.onBackPressed() else scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
        /** The app's clock goes as fast as the made-up computers' own. When it ran ahead, the app gave up on a connection that was fine. */
        private var pumped = System.nanoTime()
        override fun pump() {
            val now = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos((now - pumped).coerceAtMost(1_000_000_000)))
            pumped = now
        }
    }

    companion object {
        private val LOOKS = listOf(
            Look("412dp", "w412dp-h916dp-night-xhdpi", dark = true),
            Look("411dp", "w411dp-h891dp-xhdpi", font = 1.3f),
            Look("411dp", "w411dp-h891dp-xhdpi", font = 2f),
            Look("320dp", "w320dp-h640dp-xhdpi"),
            Look("wide", "w1000dp-h700dp-land-xhdpi"),
        )

        /** These wait minutes for the same screens that another scene shows. */
        private val ONCE = setOf("advice-setting", "recommendations-while-busy", "trouble")

        /** Robolectric cannot settle these typing dialogs on the tall phone layouts. */
        private val SMALL = setOf("copy-a-code", "first-start", "requests-with-a-code", "run-as-me", "start-work")

        internal fun looksFor(name: String): List<Look> = when (name) {
            "split-job" -> LOOKS.filter { it.size == "320dp" || it.size == "wide" }
            in SMALL -> LOOKS.filter { it.size == "320dp" }
            else -> LOOKS
        }

        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}") fun walks(): List<Array<Any?>> {
            val (at, of) = System.getenv("TOUR")?.split("/")?.map(String::toInt) ?: return listOf(arrayOf("not asked for", null))
            val walks = ALL_SCENES.filter { it.name !in ONCE }.flatMap { s -> looksFor(s.name).map { s.name to it } }
            return spreadByTime(walks, at, of, scene = { (name, _) -> name }) { (name, look) -> TourTimes.sizes["$name|${look.size}|${look.font}"] ?: TourTimes.DEFAULT_SECONDS }.map { arrayOf<Any?>(it.first, it.second) }
        }
    }
}
