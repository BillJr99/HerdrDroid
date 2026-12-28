package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * races-ae32c12e37: the backend probe runs through a remote shell, so `pgrep -f herdr-core` could
 * match this script's own command line (the word is in it) and report core present from a stale
 * socket. The script never holds the whole word now, and its pattern still finds the server by its command line.
 */
class BackendProbeScript237Test {
    @Test fun theProbeFindsTheServerAndNeverItself() {
        val script = backendProbeScript("/fixture/herdr")
        val pattern = checkNotNull(Regex("""pgrep .* -f '([^']+)'""").find(script)) { script }.groupValues[1]
        assertFalse("the probe finds its own command line: $script", Regex(pattern).containsMatchIn(script))
        assertTrue(Regex(pattern).containsMatchIn("node /opt/herdr-core/server.js"))
        assertTrue("the shell joins the path again: $script", "/.local/state/herdr-\"\"core/default/default.sock" in script)
    }
}
