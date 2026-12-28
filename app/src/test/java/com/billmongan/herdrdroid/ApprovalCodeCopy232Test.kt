package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.RESET_FIRST
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.pluginChecks
import kotlinx.coroutines.launch
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.CODE_NOT_TAKEN
import com.billmongan.herdrdroid.questions.CODE_USED_THERE
import com.billmongan.herdrdroid.questions.CodeStep
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.2: a server without a code takes the key of another one. The tools and every key here are made up. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ApprovalCodeCopy232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** [AskRig.b] has the code "s3", and [AskRig.a] has none. */
    private fun rig(test: AskRig.() -> Unit) = AskRig().run { b.codeTool.active = "s3"; try { test() } finally { close() } }
    private val AskRig.code get() = vm.waiting.code
    private val AskRig.from get() = b.codeTool
    private val AskRig.to get() = a.codeTool
    private fun AskRig.begin() { code.refresh(a.server.id); idle(); code.begin(a.server); idle() }
    private fun AskRig.copy(typed: String = from.codeOf("s3")) { code.copy(typed); idle() }
    private fun AskRig.type(typed: String) { code.confirm(typed); idle() }
    private fun ran(tool: FakeCodeTool, name: String) = tool.commands.count { "'$name'" in it }

    @Test fun theKeyGoesOverAndWorksOnlyAfterAFreshCode() = rig {
        begin()
        assertEquals(listOf(b.server.id to null), code.sources.map { it.server.id to it.note })
        code.use(b.server); copy()
        val s = checkNotNull(code.setup)
        assertEquals(CodeStep.KEY, s.step); assertEquals("the screen never has the key", "", s.key)
        assertEquals("s3", to.copied); assertNull("not before a code", to.active)
        type(from.codeOf("s3"))
        assertEquals("the code that the other server took proves nothing", CODE_USED_THERE, code.setup?.error)
        assertEquals("tried once by the app, and not again", 1, ran(to, "confirm"))
        type("000000"); assertEquals(CODE_NOT_TAKEN, code.setup?.error); assertNull(to.active)
        type(from.nextCodeOf("s3"))
        assertEquals(CodeStep.DONE, code.setup?.step); assertEquals("c1", to.active); assertEquals("s3", from.active)
        code.close(); idle()
        assertEquals("a copy that works is not taken back", 0, ran(to, "forget"))
    }

    @Test fun withoutARightCodeOfTheOtherServerNothingLeavesIt() = rig {
        begin(); code.use(b.server)
        copy("12345"); assertEquals("not six digits, no call", 0, ran(from, "export"))
        copy("000000")
        assertEquals(CodeStep.START, code.setup?.step); assertEquals(CODE_NOT_TAKEN, code.setup?.error)
        from.exit = 9; copy()
        assertEquals("Too many wrong codes. Wait ten minutes, then try again.", code.setup?.error)
        from.active = null; copy()
        assertEquals("${b.server.label} has no code any more.", code.setup?.error)
        assertEquals(0, ran(to, "import"))
    }

    @Test fun aServerThatGotACodeMeanwhileKeepsIt() = rig {
        begin(); code.use(b.server); to.active = "s8"; copy()
        assertEquals("${a.server.label} already has a code. Nothing was changed there. $RESET_FIRST", code.setup?.error)
        assertEquals("s8", to.active)
    }

    @Test fun aServerWithACodeIsOfferedNoOther() = rig {
        to.active = "s8"; begin()
        assertTrue(checkNotNull(code.setup).replace); assertTrue(code.sources.isEmpty())
        code.use(b.server); copy()
        assertNull(code.setup?.from); assertEquals(0, ran(from, "export"))
    }

    @Test fun aToolThatCannotCopySaysSo() = rig {
        from.ours = false; begin()
        assertTrue("2.3.4: its key is in a file", code.sources.single().file); assertNull(code.sources.single().note)
        from.ours = true; from.copies = false; begin()
        assertTrue("update the Approval code plugin there first" in code.sources.single().note!!)
        from.copies = true; to.ours = false; begin()
        assertTrue("${a.server.label} has a code tool of its own" in code.sources.single().note!!)
        to.ours = true; to.copies = false; begin()
        assertTrue("update the Approval code plugin on ${a.server.label} first" in code.sources.single().note!!)
    }

    @Test fun aServerWithoutACodeOrAConnectionIsNoSource() = rig {
        from.active = null; begin(); assertTrue(code.sources.isEmpty())
        from.active = "s3"; b.connection = null; begin(); assertTrue(code.sources.isEmpty())
    }

    /** 2.3.4: a server that may have a code is named, so that the user can connect it first. */
    @Test fun aServerThatIsNotConnectedIsNamedAndUsedOnceItIs() = rig {
        code.refresh(b.server.id); idle(); assertEquals(listOf(b.server.id), code.holders(a.server).map { it.id })
        seed(error = "Connection refused"); begin()
        assertEquals("still a choice", listOf(b.server.id), code.holders(a.server).map { it.id })
        assertTrue(code.sources.isEmpty()); assertFalse(code.looking)
        assertEquals(listOf(b.server.id), code.away.map { it.id })
        seed(error = null); code.begin(a.server); idle()
        assertTrue(code.away.isEmpty()); assertEquals(b.server.id, code.sources.single().server.id)
        assertEquals("nothing was asked for its key", 0, ran(from, "export"))
    }

    @Test fun aServerWithoutACodeAtTheLastLookIsNotNamed() = rig {
        from.active = null; code.refresh(b.server.id); idle()
        seed(error = "Connection refused"); begin()
        assertTrue(code.away.isEmpty()); assertTrue(code.holders(a.server).isEmpty())
    }

    @Test fun aServerWithoutThePluginAtTheLastLookIsNotNamed() = rig {
        b.plugins.listWorks = true
        val look = vm.pluginChecks.check(b.server.id)
        repeat(500) { idle(); if (!look.isCompleted) Thread.sleep(10) }
        assertEquals(false, vm.pluginChecks.known(b.server.id, AppPlugin.APPROVAL_CODE))
        seed(error = "Connection refused"); begin()
        assertTrue(code.away.isEmpty())
    }

    @Test fun anInstallThatEndsBehindTheLockOpensTheSetupAfterIt() = rig {
        state("locked", true)
        val job = vm.viewModelScope.launch { code.offer(a.server) }; idle()
        assertFalse(job.isCompleted); assertNull(code.setup)
        state("locked", false); Snapshot.sendApplyNotifications(); idle()
        assertTrue(job.isCompleted); assertEquals(a.server.id, code.setup?.server?.id)
        assertEquals(b.server.id, code.sources.single().server.id)
    }

    @Test fun cancelLeavesNoKeyOnTheOtherServer() = rig {
        begin(); code.use(b.server); copy(); assertEquals("s3", to.copied)
        code.close(); idle()
        assertNull(code.setup); assertNull(to.copied); assertNull(to.active)
        // And while the key is on its way.
        begin(); code.use(b.server)
        to.gateAt = "import"; to.gate = CompletableDeferred(); copy()
        assertEquals(CodeStep.WORKING, code.setup?.step)
        code.close(); idle(); to.gate!!.complete(Unit); idle()
        assertNull(to.copied); assertNull(code.setup); assertEquals(2, ran(to, "forget"))
    }

    @Test fun aLockStopsACopyThatHoldsTheKey() = rig {
        begin(); code.use(b.server)
        from.gateAt = "export"; from.gate = CompletableDeferred(); copy()
        vm.refreshAppLock(true); idle()
        assertNull(code.setup)
        from.gate!!.complete(Unit); idle()
        assertEquals("the key went nowhere", 0, ran(to, "import"))
        state("locked", false)
        assertEquals(CodeStep.START, code.setup?.step); assertTrue("The app was locked" in code.setup?.error!!)
        state("locked", true); copy(); assertEquals("no copy behind the lock", 0, ran(from, "export") + ran(to, "import"))
        state("locked", false)
    }

    @Test fun aLockAfterTheCopyOnlyWaitsForTheCode() = rig {
        begin(); code.use(b.server); copy()
        vm.refreshAppLock(true); idle(); assertNull(code.setup)
        state("locked", false)
        type(from.nextCodeOf("s3")); assertEquals("c1", to.active)
    }

    @Test fun aBrokenConnectionSaysThatNothingIsActive() = rig {
        begin(); code.use(b.server); to.breaksAfter = "import"; copy()
        assertEquals(CodeStep.START, code.setup?.step); assertNull(to.active)
        code.close(); idle(); assertNull("and the key is taken back", to.copied)
    }

    @Test fun theKeyIsInNoCommandLogNoticeOrState() = rig {
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        begin(); code.use(b.server); copy("000000"); copy()
        val kept = listOf(code.setup!!.key, code.setup!!.error, code.setup!!.id, code.sources.map { it.note })
        type("000000"); type(from.nextCodeOf("s3")); code.close(); idle()
        val clip = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSystemService(android.content.ClipboardManager::class.java).primaryClip
        val all = listOf(to.commands, from.commands, to.finders, from.finders, a.others, b.others, log.text(), vm.notice, vm.toast, vm.queued, kept, clip).toString()
        for (secret in listOf(from.keyOf("s3"), from.codeOf("s3"), from.nextCodeOf("s3"), "000000")) assertFalse(secret, secret in all)
        assertEquals("one call for each code that was typed", 2, ran(from, "export"))
    }
}
