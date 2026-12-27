package com.billmongan.herdrdroid

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.SessionDrawer
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class NewTaskProbeTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule(order = OUTERMOST_RULE + 1) val probe = TestRule { base, _ -> object : Statement() { override fun evaluate() = watch(base) } }
    @get:Rule val rule = createComposeRule()
    private val rig = NewTaskRig()
    @Volatile private var at = "start"

    private fun watch(base: Statement) {
        val main = Thread.currentThread()
        val stacks = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val writes = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val from = System.nanoTime()
        fun late() = System.nanoTime() - from > 25_000_000_000L
        val handle = Snapshot.registerGlobalWriteObserver { o ->
            if (late()) {
                val where = Throwable().stackTrace.filter { "herdrdroid" in it.className && "Probe" !in it.className }.take(3).joinToString("<") { "${it.fileName}:${it.lineNumber}" }
                writes.merge("${o.toString().take(80)} $where", 1, Int::plus)
            }
        }
        val sampler = Thread {
            try { while (true) {
                Thread.sleep(20)
                if (late()) main.stackTrace.filter { "herdrdroid" in it.className || "androidx.compose" in it.className }.take(7)
                    .joinToString("<") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }.let { stacks.merge(it, 1, Int::plus) }
            } } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }
        try { base.evaluate() } catch (e: Throwable) {
            fun top(m: Map<String, Int>, n: Int) = m.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { "${it.value} ${it.key}" }
            throw AssertionError("AT $at ${e.javaClass.simpleName}\nWRITES\n${top(writes, 8)}\nSTACKS\n${top(stacks, 14)}", e)
        } finally { sampler.interrupt(); handle.dispose() }
    }

    @After fun clean() { at = "clean"; rig.vm.clearForTest(); at = "cleaned" }

    private fun settle(name: String) = repeat(5) { at = "$name $it"; rule.mainClock.advanceTimeBy(500); rig.idle(); rule.waitForIdle() }

    @Test fun a_drawerOnly() { rule.setContent { SessionDrawer(rig.vm, opening = false) }; settle("drawer") }
    @Test fun b_sheet() { rule.setContent { SessionDrawer(rig.vm, opening = false) }; rule.onNodeWithText("＋ New task").performClick(); settle("sheet") }
    @Test fun c_sheetThenBack() { rule.setContent { SessionDrawer(rig.vm, opening = false) }; rule.onNodeWithText("＋ New task").performClick(); settle("sheet"); rig.vm.backNewTask(); settle("back") }
}
