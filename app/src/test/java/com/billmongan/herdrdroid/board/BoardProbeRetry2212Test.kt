package com.billmongan.herdrdroid.board

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardProbeRetry2212Test {
    @Test fun transientFailuresBackOffAndSuccessStopsInventoryRetries() {
        val retry = BoardProbeRetry()
        val connection = Any()
        assertTrue(retry.due(connection, 100L, manual = false))
        retry.record(connection, 100L, success = false)
        assertFalse(retry.due(connection, 2_099L, manual = false))
        assertTrue(retry.due(connection, 2_100L, manual = false))
        retry.record(connection, 2_100L, success = false)
        assertFalse(retry.due(connection, 6_099L, manual = false))
        assertTrue(retry.due(connection, 6_100L, manual = false))
        retry.record(connection, 6_100L, success = true)
        assertFalse(retry.due(connection, 60_000L, manual = false))
    }

    @Test fun pullAndReconnectCanProbeImmediately() {
        val retry = BoardProbeRetry()
        val old = Any()
        val new = Any()
        assertTrue(retry.due(old, 0L, manual = false))
        retry.record(old, 0L, success = false)
        assertTrue(retry.due(old, 1L, manual = true))
        assertTrue(retry.due(new, 1L, manual = false))
        retry.record(new, 1L, success = true)
        retry.record(old, 2L, success = false)
        assertFalse(retry.due(new, 3L, manual = false))
        assertTrue(retry.due(new, 3L, manual = true))
    }

    @Test fun storeReplacementReopensDiscoveryOnlyForTheCurrentConnection() {
        val retry = BoardProbeRetry()
        val connection = Any()
        assertTrue(retry.due(connection, 0L, manual = false))
        retry.record(connection, 0L, success = true)
        retry.invalidate(Any())
        assertFalse(retry.due(connection, 1L, manual = false))
        retry.invalidate(connection)
        assertTrue(retry.due(connection, 1L, manual = false))
    }
}
