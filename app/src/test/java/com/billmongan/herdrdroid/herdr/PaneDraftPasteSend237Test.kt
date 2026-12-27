package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * security-1bba3a100b: a paste label stands in for bytes no screen row shows, so a tap on Send must
 * not press Enter and send what nobody read. The refusal is registered in docs/refusals.md.
 */
class PaneDraftPasteSend237Test {
    @Test fun aPastedDraftIsRefused() {
        val why = draftSendBlock(ComposerDraft("[Pasted text #1 +12 lines]", true), Status.IDLE, "Claude")
        assertNotNull("a folded paste would be entered on unseen bytes", why)
        assertTrue("the reason names the paste: $why", why!!.startsWith("Not sent: the box holds a paste"))
    }

    @Test fun ordinaryTextStillSends() {
        assertNull(draftSendBlock(ComposerDraft("fix the build", true), Status.IDLE, "Claude"))
    }
}
