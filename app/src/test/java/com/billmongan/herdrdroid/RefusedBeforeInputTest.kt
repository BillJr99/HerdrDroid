package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.CardChanged
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.DeliveryUncertain
import com.billmongan.herdrdroid.herdr.OccupantChanged
import com.billmongan.herdrdroid.herdr.WriteRevoked
import com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput
import com.billmongan.herdrdroid.ssh.AuthRejected
import com.billmongan.herdrdroid.ssh.CommandTimeout
import com.billmongan.herdrdroid.ssh.ConnectionChanged
import com.billmongan.herdrdroid.ssh.HostKeyChanged
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which write failures prove nothing reached the pane (so recovery must not act on them). */
class RefusedBeforeInputTest {
    @Test fun refusalsBeforeAnyByteAreDefinite() {
        listOf<Throwable>(CardChanged(), CardCheckFailed(), WriteRevoked(), OccupantChanged(), ConnectionChanged(),
            UnconfirmedHostKey("SHA256:x"), HostKeyChanged("a", "b"), AuthRejected("no")).forEach {
            assertTrue(it.javaClass.simpleName, writeRefusedBeforeInput(it))
        }
    }

    @Test fun failuresThatMayHaveReachedThePaneAreNot() {
        listOf<Throwable>(DeliveryUncertain("lost"), LinkDown(RuntimeException("x")), CommandTimeout(30),
            RuntimeException("unknown")).forEach {
            assertFalse(it.javaClass.simpleName, writeRefusedBeforeInput(it))
        }
    }
}
