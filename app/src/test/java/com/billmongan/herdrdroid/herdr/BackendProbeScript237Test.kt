package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * races-ae32c12e37: the backend probe runs through a remote shell, so `pgrep -f herdr-core` could
 * match this script's own command line (the word is in it) and report core present from a stale
 * socket. The probe now matches the process name exactly.
 */
class BackendProbeScript237Test {
    @Test fun theProbeMatchesTheProcessNameNotItsOwnCommandLine() {
        val script = backendProbeScript("/fixture/herdr")
        assertFalse("the probe still matches command lines: $script", script.contains("-f herdr-core"))
        assertTrue("the probe does not match the process name: $script", script.contains("pgrep") && script.contains("-x herdr-core"))
    }
}
