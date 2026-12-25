package com.billmongan.herdrdroid.ui

import android.os.Looper
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.CodeStep
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.3.5: the setup of an approval code draws once and then waits. No state change of it starts itself again, and it asks the
 * server nothing more. Counted for four seconds of frames, so an endless loop fails here with a number and not with a full
 * memory. Nothing here waits for the screen to be idle: at 360 dp Robolectric itself never is (robolectric#8460).
 */
@RunWith(AndroidJUnit4::class)
@OptIn(InternalComposeTracingApi::class)
class ApprovalCodeRest235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** What the app's own composables, and all others, were drawn again for, and the layouts of the window in front. */
    private class Drawn(val app: Map<String, Int>, val others: Int, val layouts: Int)

    /** The tracer can't be taken away again, only replaced by one that does nothing. */
    private object Quiet : CompositionTracer {
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {}
        override fun traceEventEnd() {}
        override fun isTraceInProgress() = false
    }

    private fun frames(n: Int) = repeat(n) { rule.mainClock.advanceTimeByFrame(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun watch(frames: Int, first: () -> Unit = {}): Drawn {
        val app = sortedMapOf<String, Int>()
        var others = 0
        var layouts = 0
        val tree = WindowInspector.getGlobalWindowViews().last().viewTreeObserver
        val seen = ViewTreeObserver.OnGlobalLayoutListener { layouts++ }
        tree.addOnGlobalLayoutListener(seen)
        Composer.setTracer(object : CompositionTracer {
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { if ("com.billmongan" in info) app.merge(info.take(120), 1, Int::plus) else others++ }
            override fun traceEventEnd() {}
            override fun isTraceInProgress() = true
        })
        try { first(); frames(frames) } finally { Composer.setTracer(Quiet); if (tree.isAlive) tree.removeOnGlobalLayoutListener(seen) }
        return Drawn(app, others, layouts)
    }

    private fun setupRests() {
        val rig = AskRig()
        for (side in listOf(rig.a, rig.b)) { side.plugins.listWorks = true; side.hasTool = false; side.codeTool.there = false }
        rig.a.plugins.herdr[AppPlugin.APPROVAL_CODE.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/approval-code")
        rig.a.plugins.links += "user-totp"
        rig.a.codeTool.beside = "key: present\nlocked out: no\n"
        val code = rig.vm.waiting.code
        fun asked() = listOf(rig.a, rig.b).map { it.codeTool.commands.size + it.codeTool.finders.size + it.codeTool.besideRan.size + it.others.size }
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { PluginsSettings(rig.vm) } }
        try {
            rule.waitUntil(10_000) { rule.runOnIdle { listOf(rig.a, rig.b).all { rig.vm.pluginChecks.state(it.server.id, AppPlugin.APPROVAL_CODE) != PluginState.Checking } && code.status[rig.a.server.id]?.waits == true } }
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { code.begin(rig.a.server) }
            repeat(100) { if (code.looking) frames(1) }
            assertEquals("the older tool here is offered", listOf(rig.a.server.id), code.sources.filter { it.note == null }.map { it.server.id })
            // The tap that never came to rest in the other test: the box for the key's file comes up.
            rule.runOnUiThread { code.use(rig.a.server) }
            frames(60)
            val setup = code.setup
            assertTrue("the box for the key's file is up", setup != null && setup.step == CodeStep.START && setup.file)
            val before = asked()
            val drawn = watch(250)
            println("setup dialog: ${drawn.app.values.sum()} of the app, ${drawn.others} others, ${drawn.layouts} layouts, ${drawn.app}")
            assertEquals("nothing more is asked", before, asked())
            assertTrue("the same setup stands", setup === code.setup)
            assertTrue("drawn again without a cause: ${drawn.app}", drawn.app.values.sum() <= 10)
            // The count works: closing the setup draws the app again.
            val closed = watch(20) { rule.runOnUiThread { code.close() } }
            println("setup closed: ${closed.app.values.sum()} of the app, ${closed.others} others")
            assertTrue("nothing was counted", closed.app.isNotEmpty())
        } finally { rule.runOnUiThread { code.close(); rig.close() }; frames(5) }
    }

    @Test @Config(qualifiers = "w320dp-h1600dp") fun theSetupComesToRest() = setupRests()

    @Test @Config(qualifiers = "w360dp-h1600dp") fun theSetupComesToRestInAWiderWindow() = setupRests()

    /** The control: a plain dialog with one text field and nothing of the app in it. */
    private fun plain(): Drawn {
        // It opens afterwards: setContent waits for rest, which is what this one may never come to.
        val open = mutableStateOf(false)
        rule.setContent { if (open.value) AlertDialog({}, {}, text = { OutlinedTextField("", {}, label = { Text("Name") }, modifier = Modifier.fillMaxWidth()) }) }
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { open.value = true }
        frames(60)
        return watch(250).also { println("plain dialog: ${it.app.values.sum()} of the app, ${it.others} others, ${it.layouts} layouts") }
    }
    @Test @Config(qualifiers = "w320dp-h1600dp") fun aPlainDialogRestsInANarrowWindow() = plain().let { assertTrue("${it.layouts} layouts", it.layouts <= 10) }

    /** Why the classes with a text field in a dialog stay narrow. When this fails, Robolectric was mended, and they can be wider. */
    @Test @Config(qualifiers = "w360dp-h1600dp") fun robolectricNeverRestsWithAPlainDialogThisWide() = plain().let { assertTrue("${it.layouts} layouts", it.layouts > 100) }
}
