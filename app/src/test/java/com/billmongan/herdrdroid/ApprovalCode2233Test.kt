package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.CODE_BROKE
import com.billmongan.herdrdroid.questions.CODE_NOT_TAKEN
import com.billmongan.herdrdroid.questions.CodeState
import com.billmongan.herdrdroid.questions.CodeStep
import com.billmongan.herdrdroid.questions.authenticatorLink
import com.billmongan.herdrdroid.questions.keyGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: setting up the key behind a server's approval codes, against a made-up tool. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ApprovalCode2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) = AskRig().run { try { test() } finally { close() } }
    private val AskRig.code get() = vm.waiting.code
    private val AskRig.tool get() = a.codeTool
    private fun AskRig.state(): CodeState { code.refresh(a.server.id); idle(); return code.status.getValue(a.server.id).state }
    private fun AskRig.start() { state(); code.begin(a.server); idle() }
    private fun AskRig.make(old: String = "") { code.create(old); idle() }
    private fun AskRig.type(typed: String) { code.confirm(typed); idle() }

    @Test fun theServerSaysWhatThereIs() = rig {
        assertEquals(CodeState.NONE, state())
        tool.pending = "s9"; assertEquals("a setup that was stopped", CodeState.NONE, state())
        tool.active = "s1"; assertEquals(CodeState.SET, state())
        tool.old = true; assertEquals(CodeState.OLD_TOOL, state()); tool.old = false
        tool.exit = 5; assertEquals(CodeState.REFUSED, state())
        tool.there = false; assertEquals(CodeState.NO_TOOL, state())
        a.hasTool = false; assertEquals(CodeState.NO_QUEUE, state())
        a.connection = null; assertEquals(CodeState.AWAY, state())
        assertFalse("no file is read for it", (tool.commands + tool.finders + a.others).any { "cat " in it || "state" in it })
    }

    /** 2.3.5 (the user: "Run as me needs a code tool ... but it should already be there"): a tool older than the plugin's. */
    @Test fun aPlainToolIsReadByItsTwoLinesAndLeftAlone() = rig {
        for ((said, want) in listOf("key: present\nlocked out: no\n" to CodeState.SET, "key: present\nlocked out: no" to CodeState.SET,
            "key: missing\nlocked out: no\n" to CodeState.NONE, "key: present\nlocked out: yes\n" to CodeState.LOCKED)) {
            tool.plain = said
            assertEquals(said, want, state()); assertTrue(said, code.status.getValue(a.server.id).plain)
            code.begin(a.server); idle()
            assertNull("nothing is set up or replaced there", code.setup)
        }
        for (said in listOf("", "key: present\n", "key: present\nlocked out: maybe\n", "key: yes\nlocked out: no\n", "Key: present\nlocked out: no\n",
            "note\nkey: present\nlocked out: no\n", "key: present\nlocked out: no\nmore\n", "PASS\n")) {
            tool.plain = said
            assertEquals(said, CodeState.OLD_TOOL, state()); assertFalse(code.status.getValue(a.server.id).plain)
        }
        assertEquals(emptyList<String>(), tool.commands.filter { "'create'" in it || "'replace'" in it || "'check'" in it })
    }

    /** The older tool goes on until the plugin's own has a key, and then the plugin's is used. */
    @Test fun theOlderToolIsUsedUntilTheNewOneHasAKey() = rig {
        tool.beside = "key: present\nlocked out: no\n"
        assertEquals(CodeState.SET, state())
        code.status.getValue(a.server.id).let { assertTrue(it.waits && it.plain && it.tool.endsWith("/bin/demo-totp")) }
        start()
        assertFalse("a new key, not a replaced one", checkNotNull(code.setup).replace)
        make(); type(tool.codeOf("s1"))
        assertEquals(CodeStep.DONE, code.setup?.step)
        assertEquals(CodeState.SET, state())
        code.status.getValue(a.server.id).let { assertTrue(!it.waits && !it.plain && "/plugins/approval-code/" in it.tool) }
        assertEquals("the older tool is only asked how it is", setOf("status"), tool.besideRan.toSet())
    }

    @Test fun onlyARightCodeTurnsItOn() = rig {
        start(); make()
        val s = checkNotNull(code.setup)
        assertEquals(CodeStep.KEY, s.step); assertEquals(tool.keyOf("s1"), s.key)
        assertNull(tool.active)
        type("12345"); assertEquals("not six digits", 0, tool.commands.count { "'confirm'" in it })
        type("000000")
        assertEquals(CODE_NOT_TAKEN, code.setup?.error); assertEquals("the key is still there to scan", s.key, code.setup?.key)
        assertNull(tool.active)
        type(tool.codeOf("s1"))
        assertEquals(CodeStep.DONE, code.setup?.step); assertEquals("", code.setup?.key)
        assertEquals("s1", tool.active)
        code.close(); idle()
        assertNull(code.setup); assertEquals(CodeState.SET, code.status.getValue(a.server.id).state)
    }

    @Test fun aStoppedSetupLeavesNothingActive() = rig {
        start(); make(); code.close(); idle()
        assertNull(tool.active); assertEquals(CodeState.NONE, code.status.getValue(a.server.id).state)
        start(); make()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(601))
        assertEquals(CodeStep.START, code.setup?.step); assertEquals("", code.setup?.key)
        assertNull(tool.active)
    }

    @Test fun aKeyThatIsSetIsNotReplacedByCreateAndNotWithoutACode() = rig {
        start(); tool.active = "s7"
        make()
        assertEquals("A code is already set up on this server. Close this and tap Replace.", code.setup?.error); assertEquals("", code.setup?.key)
        code.close(); start()
        assertTrue(checkNotNull(code.setup).replace)
        make(); assertEquals("no code, no call", 0, tool.commands.count { "'replace'" in it })
        make("000000"); assertEquals(CODE_NOT_TAKEN, code.setup?.error); assertEquals("", code.setup?.key)
        make(tool.codeOf("s7")); assertEquals(CodeStep.KEY, code.setup?.step)
        assertEquals("the old one works until then", "s7", tool.active)
        type(tool.codeOf("s1")); assertEquals("s1", tool.active)
    }

    @Test fun aBrokenConnectionNeverClaimsMoreThanTheServerSays() = rig {
        start(); tool.breaksAfter = "create"; make()
        assertEquals(CodeStep.START, code.setup?.step); assertEquals(CODE_BROKE, code.setup?.error); assertNull(tool.active)
        make(); tool.breaksBefore = "confirm"; type(tool.codeOf("s2"))
        assertEquals(CodeStep.KEY, code.setup?.step); assertNull(tool.active)
        tool.breaksAfter = "confirm"; type(tool.codeOf("s2"))
        assertEquals("the server has it", CodeStep.DONE, code.setup?.step); assertEquals("s2", tool.active)
        // When a key is replaced, a server that has "a" code set may still have the old one.
        code.close(); start(); make(tool.codeOf("s2")); tool.breaksBefore = "confirm"; type(tool.codeOf("s3"))
        assertEquals(CodeStep.KEY, code.setup?.step); assertEquals("s2", tool.active)
    }

    @Test fun aSetupThatANewerOneEndedStartsAgain() = rig {
        start(); make(); tool.pending = "s5"; type(tool.codeOf("s1"))
        assertEquals(CodeStep.START, code.setup?.step); assertEquals("", code.setup?.key); assertNull(tool.active)
    }

    @Test fun theKeyAndTheCodesAreInNoCommandLogOrNotice() = rig {
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        start(); make()
        val s = checkNotNull(code.setup)
        type("000000"); type(tool.codeOf("s1")); code.close(); start(); make(tool.codeOf("s1"))
        val all = tool.commands.toString() + tool.finders + a.others + log.text() + vm.notice + vm.queued + s + code.setup
        for (secret in listOf(tool.keyOf("s1"), tool.keyOf("s2"), tool.codeOf("s1"), "000000")) assertFalse(secret, secret in all)
    }

    @Test fun whileLockedNothingIsShownOrMade() = rig {
        start(); state("locked", true)
        assertNull(code.setup); make(); assertEquals(0, tool.made)
        state("locked", false)
    }

    @Test fun aNameThatWasTypedBeforeIsIgnoredAndForgotten() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val saved = app.getSharedPreferences("app", android.content.Context.MODE_PRIVATE)
        saved.edit().putString("toolNames", """{"code|fixture-a":"gatekeeper-codes","queue|fixture-a":"gatekeeper"}""").commit()
        rig {
            assertFalse(saved.contains("toolNames"))
            assertEquals(CodeState.NONE, state())
            val asked = (tool.finders + tool.commands).joinToString()
            assertTrue("user-totp" in asked && "user-ask-queue" in asked)
            assertFalse("gatekeeper" in asked)
        }
    }

    @Test fun theLinkIsTheOneThatAuthenticatorsRead() {
        assertEquals("otpauth://totp/HerdrDroid:My%20desk%26x?secret=ABCDEFGH234567AB&issuer=HerdrDroid&algorithm=SHA1&digits=6&period=30", authenticatorLink("ABCDEFGH234567AB", "My desk&x"))
        assertEquals("ABCD EFGH 2345 67", keyGroups("ABCDEFGH234567"))
    }
}
