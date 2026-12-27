package com.billmongan.herdrdroid.herdr

/**
 * 2.3.1: Oh My Pi waiting on the approval of a long command, drawn as version 19 draws it on a pane [width] columns wide:
 * the tool box that runs above it (a time limit and a heredoc in its body), the "⎋" row with a note on its right, the
 * approval with its command and its key hints cut at the width, and the status row. [tick] moves the spinner and both
 * running times on. All words are invented.
 */
internal object OmpLongApproval {
    const val COMMAND = "cd /home/user/work/sample-garden-app && timeout 1700 run-checks --copy . --image sample-checks:0123456789ab --name garden-long-checks -- bash -c 'cd /work/app && bash -c \"source /dev/stdin\" <<EOF\n" +
        "\$(sed -n \"1,70p\" tools/setup.sh)\nEOF\ng testGardenUnit 2>&1 | tail -40'"
    const val OTHER = "cd /home/user/work/other-garden && make publish"
    private const val HINTS = "↑/↓ choose · ⏎ select · Ctrl+⏎/Ctrl+Q approve · ⎋ deny · Ctrl+O details · type to deny and steer"
    val WIDTHS = listOf(57, 60, 91, 93, 134)

    private const val OFF = "\u001B[0m"
    private const val GREY = "\u001B[38;2;42;48;56m"
    private const val MUTED = "\u001B[38;2;141;148;163m"
    private const val BLUE = "\u001B[38;2;0;180;255m"

    /** A row inside a box, cut at [n] columns with an "…" in another colour, as the pane's styled read has it. */
    private fun cut(text: String, n: Int, style: String) =
        if (text.length <= n) "$style$text$OFF" + " ".repeat(n - text.length) else "$style${text.take(n - 1)}$OFF…"

    fun toolBox(width: Int, tick: Int = 0): String {
        val n = width - 4
        fun edge(left: String, words: String, right: String) = "$BLUE$left$words${"─".repeat(maxOf(1, width - 1 - left.length - words.length))}$right$OFF"
        return (listOf(edge("╭─── ", "Running tests via inner setup ", "╮")) + listOf(
            "  cd /home/user/work/sample-garden-app", "    && ⏱ 1700s run-checks --copy . -- bash -c ⟦bash ↓⟧",
            "      cd /work/app && bash -c \"source /dev/stdin\" <<EOF", "      EOF", "      g testGardenUnit 2>&1 | tail -40",
        ).map { "$BLUE│$OFF ${cut(it, n, "")} $BLUE│$OFF" } + edge("╰─── ", "elapsed 8m${5 + tick}s ", "╯")).joinToString("\r\n")
    }

    fun status(width: Int, tick: Int = 0): String {
        val spin = '⠦' + tick % 3
        val left = " $spin ${9 + tick}m > " + (if (width < 70) "📁 …rden " else "◑ sample__Model-2.5 > 📁 ~/work/garden ") + "▶────────20%"
        return "\u001B[48;2;15;18;22m$left${"─".repeat(maxOf(2, width - left.length - 8))}┃───1M─$OFF\r\n$BLUE╰─ $OFF"
    }

    fun screen(width: Int, tick: Int = 0, command: String = COMMAND, selected: Int = 0): String {
        val n = width - 4
        fun row(text: String, style: String) = "$GREY│$OFF ${cut(text, n, style)} $GREY│$OFF"
        val note = "📋 CARD: Continue first task"
        val action = "  ⎋ Running tests via inner setup"
        return (listOf(" Running the new tests through the inner script.", "", toolBox(width, tick), "",
            action + (if (width < 70) "" else " ".repeat(width - action.length - note.length - 1) + note),
            "$GREY╭─$OFF$BLUE Allow tool: bash $OFF$GREY${"─".repeat(width - 21)}╮$OFF",
            row("Command: " + command.lines().first() + (if (command.lines().size > 1) " …" else ""), BLUE)) +
            listOf("Approve", "Approve bash for this session", "Deny").mapIndexed { i, o -> row((if (i == selected) "❯ " else "  ") + o, "") } +
            listOf("$GREY├${"─".repeat(width - 2)}┤$OFF", row(HINTS, MUTED), "$GREY╰${"─".repeat(width - 2)}╯$OFF", status(width, tick))).joinToString("\r\n")
    }

    /** The approval is answered: the tool box runs on, over the empty input box. */
    fun running(width: Int, tick: Int = 0): String = toolBox(width, tick) + "\r\n\r\n" + status(width, tick)
}
