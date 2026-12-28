package com.billmongan.herdrdroid

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.NeedsStep
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.BAD_KEY_PATH
import com.billmongan.herdrdroid.questions.CODE_BROKE
import com.billmongan.herdrdroid.questions.CODE_NOT_TAKEN
import com.billmongan.herdrdroid.questions.CODE_RAN_OUT
import com.billmongan.herdrdroid.questions.CODE_USED_THERE
import com.billmongan.herdrdroid.questions.CodeState
import com.billmongan.herdrdroid.questions.CodeStep
import com.billmongan.herdrdroid.questions.NO_KEY_IN_FILE
import com.billmongan.herdrdroid.questions.RESET_FIRST
import com.billmongan.herdrdroid.questions.codeAt
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.4: a server's code goes to another one on demand, from the plugin's tool or from a key file. Tools and keys are made up. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ApprovalCodeShare234Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** [AskRig.b] has the code "s3", and [AskRig.a] has none. */
    private fun rig(test: AskRig.() -> Unit) = AskRig().run {
        b.codeTool.active = "s3"; code.clock = { NOW }
        code.refresh(a.server.id); code.refresh(b.server.id); idle()
        try { test() } finally { close() }
    }
    private val AskRig.code get() = vm.waiting.code
    private val AskRig.from get() = b.codeTool
    private val AskRig.to get() = a.codeTool
    private fun AskRig.share() { code.share(b.server); idle() }
    private fun AskRig.copy(typed: String) { code.copy(typed); idle() }
    private fun ran(tool: FakeCodeTool, name: String) = tool.commands.count { "'$name'" in it }
    private val AskRig.key get() = from.keyOf("s3")
    /** The code of the key itself, [steps] from now, as the phone works it out. */
    private fun AskRig.real(steps: Int = 0) = codeAt(key, NOW / 30_000 + steps)
    private fun AskRig.ownTool(content: String = "$key\n") {
        from.ours = false; from.file = ExecResult(0, content, "")
        share(); code.shareWith(a.server); code.path = " ~/keys/code "
    }

    @Test fun oneCodeIsEnoughWhenBothServersTakeIt() = rig {
        to.alsoTakes = from.codeOf("s3")
        share()
        assertEquals(CodeStep.CHOOSE, code.setup?.step); assertEquals(listOf(a.server.id to null), code.targets.map { it.server.id to it.note })
        assertEquals("choosing asks for no key", 0, ran(from, "export"))
        code.shareWith(a.server)
        assertEquals(CodeStep.START, code.setup?.step); assertEquals(a.server.id, code.setup?.server?.id); assertEquals(b.server.id, code.setup?.from?.id)
        copy(from.codeOf("s3"))
        assertEquals(CodeStep.DONE, code.setup?.step); assertEquals("c1", to.active); assertEquals("s3", from.active)
        assertEquals(1, ran(from, "export")); assertEquals(1, ran(to, "confirm"))
        code.close(); idle(); assertEquals(0, ran(to, "forget"))
    }

    @Test fun aSecondCodeIsAskedForOnlyAfterARefusal() = rig {
        share(); code.shareWith(a.server); copy(from.codeOf("s3"))
        assertEquals(CodeStep.KEY, code.setup?.step); assertEquals(CODE_RAN_OUT, code.setup?.error); assertEquals(1, ran(to, "confirm"))
        code.confirm(from.codeOf("s3")); idle()
        assertEquals(CODE_USED_THERE, code.setup?.error); assertEquals("the same code is sent once", 1, ran(to, "confirm"))
        code.confirm(from.nextCodeOf("s3")); idle()
        assertEquals("c1", to.active)
    }

    @Test fun aServerThatCantGetItSaysWhy() = rig {
        fun note() = code.targets.single().run { note to install }
        to.active = "s8"; share()
        assertEquals("It already has a code. $RESET_FIRST" to false, note())
        code.shareWith(a.server); assertEquals("nothing is overwritten", CodeStep.CHOOSE, code.setup?.step)
        to.active = null; to.there = false; share(); assertEquals("It does not have the Approval code plugin yet." to true, note())
        to.there = true; to.copies = false; share(); assertTrue("Update" in note().first!!)
        to.copies = true; to.ours = false; share(); assertTrue("of its own" in note().first!!)
        to.ours = true; from.copies = false; share()
        assertTrue(code.targets.isEmpty()); assertEquals("Update the Approval code plugin on ${b.server.label} first.", code.setup?.error)
    }

    @Test fun aServerThatIsNotConnectedSaysSo() = rig {
        to.active = "s8"; code.refresh(a.server.id); idle()
        seed(error = "Connection refused"); code.share(a.server); idle()
        assertEquals("Not connected. Connect it first.", code.targets.single().note)
    }

    @Test fun aServerWithoutACodeHasNothingToShare() = rig { code.share(a.server); idle(); assertNull(code.setup) }

    @Test fun theInstallOfferLeadsToThePluginsOwnQuestion() = rig {
        a.plugins.listWorks = true; to.there = false; share(); code.installOn(a.server)
        repeat(500) { idle(); if (vm.pluginChecksStep() == null) Thread.sleep(10) }
        assertNull(code.setup); assertEquals(NeedsStep.Ready, vm.pluginChecksStep())
        assertTrue("only a question", a.plugins.ran.isEmpty())
    }
    private fun AppViewModel.pluginChecksStep() = pluginChecks.needsStep("fixture-a", AppPlugin.APPROVAL_CODE)

    @Test fun aSetupCantBeClosedWhileTheNewServerChecksTheCode() = rig {
        to.alsoTakes = from.codeOf("s3"); share(); code.shareWith(a.server)
        to.gateAt = "confirm"; to.gate = CompletableDeferred(); copy(from.codeOf("s3"))
        assertEquals(CodeStep.WORKING, code.setup?.step); assertTrue(code.confirming)
        code.close(); idle()
        assertEquals("it waits for the answer", CodeStep.WORKING, code.setup?.step); assertEquals(0, ran(to, "forget"))
        to.gate!!.complete(Unit); idle()
        assertEquals(CodeStep.DONE, code.setup?.step); assertEquals("c1", to.active)
        code.close(); idle(); assertNull(code.setup); assertEquals(CodeState.SET, code.status[a.server.id]?.state)
    }

    @Test fun aCodeThatTheOtherServerMayHaveTakenIsNotSentToItAgain() = rig {
        share(); code.shareWith(a.server)
        from.breaksAfter = "export"; copy(from.codeOf("s3")); assertEquals(CODE_BROKE, code.setup?.error)
        copy(from.codeOf("s3")); assertEquals(CODE_USED_THERE, code.setup?.error); assertEquals(1, ran(from, "export"))
        code.close(); idle(); share(); code.shareWith(a.server)
        to.breaksAfter = "import"; copy(from.codeOf("s3")); assertEquals(CODE_BROKE, code.setup?.error)
        copy(from.codeOf("s3")); assertEquals(CODE_USED_THERE, code.setup?.error); assertEquals(2, ran(from, "export"))
        copy("000000"); assertEquals("another one is", CODE_NOT_TAKEN, code.setup?.error); assertEquals(3, ran(from, "export"))
        code.close(); idle(); assertNull("the first try is still taken back", to.copied)
    }

    @Test fun aCopyThatSentNothingTakesNothingBack() = rig {
        // Another phone's copy waits there for its code.
        to.pending = "c9"; to.copied = "s8"
        share(); code.shareWith(a.server); code.close(); idle()
        share(); code.shareWith(a.server); copy("000000"); assertEquals(CODE_NOT_TAKEN, code.setup?.error); code.close(); idle()
        share(); code.shareWith(a.server); from.gateAt = "export"; from.gate = CompletableDeferred(); copy(from.codeOf("s3"))
        vm.refreshAppLock(true); idle(); from.gate!!.complete(Unit); idle(); state("locked", false); code.close(); idle()
        assertEquals(0, ran(to, "forget")); assertEquals("s8", to.copied)
    }

    // ---- the key in a file ----

    @Test fun aKeyFileIsReadOnceAndItsKeyGoesOver() = rig {
        ownTool(); assertTrue(code.setup!!.file)
        to.alsoTakes = real(); copy(real())
        assertEquals(code.setup?.error, CodeStep.DONE, code.setup?.step); assertEquals("s3", (0..9).map { "s$it" }.first { from.keyOf(it) == key })
        assertEquals(1, from.fileReads.size); assertTrue("\"\$HOME\"/" in from.fileReads.single() && "keys/code" in from.fileReads.single())
        assertEquals("the server's own tool is asked for no key and no check", 0, ran(from, "export") + ran(from, "check"))
        code.close(); idle()
        // The path is kept for that server, and nothing else.
        to.active = null; share(); code.shareWith(a.server); assertEquals("~/keys/code", code.path)
    }

    @Test fun aLinkInTheFileWorksFromTheOtherSideToo() = rig {
        from.ours = false; from.file = ExecResult(0, "otpauth://totp/Demo?secret=$key&digits=6", "")
        code.begin(a.server, pick = b.server); idle()
        assertTrue(code.setup!!.file); code.path = "/srv/code"
        to.alsoTakes = real(-1); copy(real(-1)); assertEquals(CodeStep.DONE, code.setup?.step)
    }

    @Test fun aWrongOrOldCodeStopsOnThePhone() = rig {
        ownTool()
        for (typed in listOf(real(-2), real(2), real().reversed().let { if (it == real()) "000000" else it })) {
            copy(typed)
            assertEquals(CodeStep.START, code.setup?.step); assertTrue(code.setup?.error!!, "Nothing was sent to ${a.server.label}" in code.setup?.error!!)
        }
        assertEquals(0, ran(to, "import") + ran(to, "confirm"))
    }

    @Test fun aBadFileOrPathStopsBeforeTheOtherServer() = rig {
        ownTool()
        code.path = "keys/code"; copy(real()); assertEquals(BAD_KEY_PATH, code.setup?.error); assertTrue(from.fileReads.isEmpty())
        code.path = "~/keys/code"
        for ((exit, said) in listOf(21 to "is a link", 22 to "no such file", 23 to "another user", 24 to "Other users", 25 to "too big")) {
            from.file = ExecResult(exit, "", ""); copy(real()); assertTrue(code.setup?.error!!, said in code.setup?.error!!)
        }
        for (content in listOf("hello", "otpauth://totp/x?secret=$key&algorithm=SHA256", "otpauth://totp/x?secret=$key&digits=8", "$key $key")) {
            from.file = ExecResult(0, content, ""); copy(real()); assertEquals(NO_KEY_IN_FILE, code.setup?.error)
        }
        assertEquals(0, ran(to, "import"))
    }

    @Test fun aLockOrCancelWhileTheFileIsReadStopsTheCopy() = rig {
        ownTool()
        from.gateAt = "key-file"; from.gate = CompletableDeferred(); copy(real())
        assertEquals(CodeStep.WORKING, code.setup?.step)
        vm.refreshAppLock(true); idle(); from.gate!!.complete(Unit); idle()
        assertEquals(0, ran(to, "import")); state("locked", false)
        assertTrue("The app was locked" in code.setup?.error!!)
        from.gate = CompletableDeferred(); copy(real()); code.close(); idle(); from.gate!!.complete(Unit); idle()
        assertNull(code.setup); assertEquals(0, ran(to, "import"))
    }

    @Test fun aConnectionThatBreaksAfterTheImportLeavesNothing() = rig {
        ownTool(); to.breaksAfter = "import"; copy(real())
        assertEquals(CodeStep.START, code.setup?.step); assertEquals(CODE_BROKE, code.setup?.error); assertNull(to.active)
        code.close(); idle(); assertNull("the waiting copy is forgotten", to.copied); assertNull(to.pending)
    }

    @Test fun nothingSecretIsInAnyMessageCommandLogOrSetting() = rig {
        DiagLog.log("test", "start")
        val said = mutableListOf<String?>()
        ownTool("$key extra"); copy(real()); said += code.setup?.error
        from.file = ExecResult(0, key, ""); copy(real(2)); said += code.setup?.error
        copy(real()); said += code.setup?.run { error + this.key + id }
        code.confirm("000000"); idle(); said += code.setup?.error; assertEquals(CODE_NOT_TAKEN, code.setup?.error)
        code.confirm(from.nextCodeOf("s3")); idle(); assertEquals("c1", to.active)
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val kept = app.getSharedPreferences("plugins", android.content.Context.MODE_PRIVATE).all.toString()
        assertTrue("~/keys/code" in kept.replace("\\/", "/"))
        val clip = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip
        val all = listOf(said, kept, clip, to.commands, from.commands, from.fileReads, a.others, b.others, DiagLog.text(), vm.notice, vm.toast).toString()
        for (secret in listOf(key, real(), real(2), from.nextCodeOf("s3"))) assertFalse("a secret in what is kept or said", secret in all)
    }

    private companion object { const val NOW = 1_800_000_015_000L }
}
