package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.IdleMainLooperRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * hd232-keep item 5: the digits of an approval code are held on the batch, so turning the phone does not wipe a
 * half-typed code, and they go when the code goes or when you tap Do not send.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ApprovalCodeDigits232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun batch(): ApprovalBatch {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext())
        return ApprovalBatch(vm, WaitingOnYou(vm))
    }

    @Test fun typing_builds_the_code_and_a_short_field_keeps_what_was_typed() {
        val b = batch()
        assertNull(b.typeDigits("1"))
        assertEquals("1", b.codeDigits)
        assertNull(b.typeDigits("23"))
        assertEquals("123", b.codeDigits)
    }

    @Test fun six_digits_are_handed_over_once_and_then_cleared() {
        val b = batch()
        assertEquals("123456", b.typeDigits("123456"))
        assertEquals("", b.codeDigits, "the code that went is cleared")
        assertNull(b.typeDigits("123456"), "and cannot be sent twice")
    }

    @Test fun only_digits_count() {
        val b = batch()
        b.typeDigits("1a2b3c4")
        assertEquals("1234", b.codeDigits)
    }

    @Test fun do_not_send_clears_what_was_typed() {
        val b = batch()
        b.typeDigits("12")
        b.clearDigits()
        assertEquals("", b.codeDigits)
    }
}
