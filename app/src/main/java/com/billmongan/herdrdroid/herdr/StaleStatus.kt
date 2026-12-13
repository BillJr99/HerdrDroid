package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (Bill, 2026-12-10: "stuck-status detector"): a pane herdr calls working whose screen has not
 * changed for [STALE_AFTER_MS] is marked stale, so a pane that says working while nothing moves reads
 * as stuck. The marker is display only: the pane's herdr [Status] is left unchanged, and a hash change
 * or a status change clears it. Idle, done and unknown panes are never stale.
 *
 * The screen is hashed per poll after [normalize], which removes the parts that move while an agent
 * works: the spinner glyph, the elapsed timer and the token rate. A new line of real output still
 * changes the hash. The clock is injected, so the tests drive it.
 */
internal class StaleStatus(private val now: () -> Long) {
    private data class Seen(val hash: Int, val since: Long, val status: Status)

    private val seen = HashMap<String, Seen>()

    /**
     * Offers one poll's screen for [pane] on [server]. True when the pane is working and its normalized
     * screen has been the same since [STALE_AFTER_MS] ago. A status other than working, a new status, or a
     * changed screen clears the mark and returns false.
     *
     * [occupant] is the pane's occupant digest (agent, session, terminal, tab, workspace and folder), the
     * same fields as the card occupant check. A reused pane id whose occupant changed starts a fresh wait
     * instead of inheriting the previous occupant's clock.
     */
    @Synchronized fun offer(server: String, pane: String, occupant: String, status: Status, screen: String): Boolean {
        val key = key(server, pane, occupant)
        if (status != Status.WORKING) {
            seen.remove(key)
            return false
        }
        val hash = normalize(screen).hashCode()
        val at = now()
        val old = seen[key]
        if (old == null || old.status != status || old.hash != hash) {
            seen[key] = Seen(hash, at, status)
            return false
        }
        return at - old.since >= STALE_AFTER_MS
    }

    /** Drops every pane not in [keys], so a reused id cannot inherit an old mark. */
    @Synchronized fun retain(keys: Set<String>) { seen.keys.retainAll(keys) }

    private fun key(server: String, pane: String, occupant: String) = "$server|$pane|$occupant"

    companion object {
        /** Ten minutes without a screen change while working, the one place the default lives. */
        const val STALE_AFTER_MS = 10 * 60_000L

        private val BRAILLE = Regex("[\u2800-\u28FF]")
        private val TIMER = Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:ms|s|m|h)\\b")
        private val RATE = Regex("\\b\\d+(?:\\.\\d+)?\\s*tok/s\\b")
        private val CLOCK = Regex("\\bdone\\s+\\d{1,2}:\\d{2}(?::\\d{2})?\\s*(?:AM|PM)?\\b", RegexOption.IGNORE_CASE)
        private val SPINNER = Regex("[\\u273B\\u273A\\u273D\\u23F8\\u23F5\\u23EF\\u23F9]")

        /** The screen without the parts that move while an agent works, one line per row, for hashing. */
        fun normalize(screen: String): String = screen.lines()
            .map { it.trim().replace("\r", "") }
            .filter { it.isNotBlank() }
            .map { line ->
                line.replace(BRAILLE, "*")
                    .replace(RATE, "R")
                    .replace(TIMER, "T")
                    .replace(CLOCK, "TIME")
                    .replace(SPINNER, "*")
            }
            .filter { !isChrome(it) }
            .joinToString("\n")

        /**
         * A row that is only the agent's key hints or status chrome, never a content change. The literals
         * mirror the hint rows the tab parser already treats as chrome (the `cardLine` list in TabsScreen):
         * a new or reworded hint belongs here too, or its row counts as content and restarts the clock.
         */
        private fun isChrome(line: String): Boolean {
            val t = line.trim()
            return t.startsWith("esc to interrupt") ||
                t.startsWith("tab to add notes") ||
                t.startsWith("ctrl+f fullscreen") ||
                t.startsWith("Press ctrl+b to move running work") ||
                t == "? for shortcuts" ||
                t == "← for agents" ||
                t.startsWith("enter submit")
        }
    }
}
