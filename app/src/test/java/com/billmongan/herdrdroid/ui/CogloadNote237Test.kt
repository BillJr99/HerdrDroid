package com.billmongan.herdrdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * races-17ff53439e: a Needs failure sets the plugin note, then the automatic Since poll succeeded
 * and cleared it unconditionally. A successful Since now leaves the Needs error on screen; any
 * other successful section still clears it.
 */
class CogloadNote237Test {
    @Test fun sinceKeepsANeedsError() {
        assertEquals("Needs you failed", cogloadSuccessNote("Needs you failed", "Since"))
    }

    @Test fun anyOtherSuccessClearsTheNote() {
        assertNull(cogloadSuccessNote("Needs you failed", "Health"))
        assertNull(cogloadSuccessNote(null, "Since"))
    }
}
