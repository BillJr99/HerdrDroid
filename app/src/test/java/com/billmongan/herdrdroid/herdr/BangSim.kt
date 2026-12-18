package com.billmongan.herdrdroid.herdr

/**
 * 2.2.19 test seam: how an agent's screen answers Execute's two writes, "!" alone and then the command with Enter,
 * as captured in each agent (screens/<agent>/run-as-command-2219/).
 */
internal class BangSim(var screen: String) {
    /** The screen after "!" ([bang]), or null to put the "!" in place of the empty box's prompt glyph. */
    var bang: String? = null
    /** The screen after the command and Enter ([run]), or null to show the command above the screen before "!". */
    var after: String? = null
    private var idle = screen

    /** Applies one write the app sent to the pane. */
    fun write(command: String) {
        when {
            "'pane' 'send-text'" in command -> {
                idle = screen
                screen = bang ?: promptToBang(screen)
            }
            "'pane' 'run'" in command -> {
                val typed = Regex("""'pane' 'run' '[^']*' '([^']*)'""").find(command)?.groupValues?.get(1).orEmpty()
                screen = after ?: "! $typed\n  \u23bf  ok\n$idle"
            }
        }
    }

    companion object {
        /** The empty box's last prompt glyph row ("❯", ">") with the glyph replaced by "!"; unchanged when none. */
        fun promptToBang(screen: String): String {
            val rows = screen.split('\n').toMutableList()
            val i = rows.indexOfLast { it.trim() == "\u276f" || it.trim() == ">" }
            if (i < 0) return screen
            rows[i] = rows[i].replaceFirst(Regex("[\u276f>]"), "!")
            return rows.joinToString("\n")
        }
    }
}
