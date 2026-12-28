package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user, 2026-12-04: "able to recover when panes are stuck automatically preferably by auto
 * detecting and responding automatically"). The decisions behind the app's automatic recoveries, kept
 * free of Android and the connection so each one is tested on its own against real screens.
 *
 * Every recovery here is a read first. A write happens only when the read proves what is there, and it
 * goes through the same guarded path a tap uses (occupant, exact screen, write permit). Nothing here
 * ever answers a question or an approval, picks an option, or types into a shell prompt.
 */
internal object LostEnter {
    /** The first look after a send: an agent that took the message has emptied its box well before this. */
    const val FIRST_LOOK_MS = 2_500L
    /** Between looks. */
    const val LOOK_EVERY_MS = 2_000L
    /** Looks before the watch stops without acting. */
    const val MAX_LOOKS = 5
    /** Looks in a row that must show the same sent text, idle, before Enter is pressed once. */
    const val STABLE_LOOKS = 2
    /**
     * 2.3.2: looks at a muse pane, about a minute. muse empties its box, and only when it gives up on the
     * message ("Message not sent ... draft restored") puts the text back.
     */
    const val MUSE_LOOKS = 30
    /** Longer text wraps over rows the box reader may not join exactly; it is left to Send draft. */
    const val MAX_CHARS = 2_000

    enum class Verdict {
        /** The input box is empty: the message went in (or was never typed), nothing to do. */
        EMPTY,
        /** The box holds exactly the sent text, the agent is idle and no dialog is open: Enter may go. */
        SUBMIT,
        /** Not readable yet, or the agent is busy: look again. */
        WAIT,
        /** The box holds other text (typed at the computer, or edited): never touched. */
        OTHER_TEXT,
        /** A question, approval, usage panel or suggestion list is open: never touched. */
        BLOCKED,
    }

    /**
     * Text the watch may press Enter for: not a command (Enter could pick a suggestion), not blank, not huge.
     * 2.2.17: a Send a secret path ([SecretDrop.isSecretPath]) is a message, not a command, so its Enter is watched too.
     */
    fun eligible(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && (!t.startsWith("/") || SecretDrop.isSecretPath(t)) && !t.startsWith("!") && t.length <= MAX_CHARS
    }

    /** The sent text and a box's text are the same message once runs of whitespace (wrapping) are set aside. */
    fun same(sent: String, boxText: String): Boolean {
        val a = squash(sent)
        // 2.2.20: a box cuts a path that is too long for one row, so where it wraps says nothing.
        return a.isNotEmpty() && (a == squash(boxText) || typedPath(sent) && sent.filterNot(Char::isWhitespace) == boxText.filterNot(Char::isWhitespace))
    }

    private val OWN_FILE = Regex("""\s/\S*/\.herdrdroid/inbox/\S""")

    /**
     * 2.2.20: [sent] is or names the path of a file the app saved (a secret, an attachment, a long text), so that "/"
     * word is not a command or a suggestion to pick.
     */
    fun typedPath(sent: String): Boolean = sent.trim().let { SecretDrop.isSecretPath(it) || eligible(it) && OWN_FILE.containsMatchIn(it) }

    private fun squash(t: String) = t.trim().replace(Regex("""\s+"""), " ")

    private val MUSE_RESTORED = Regex("""(?m)^\s*!\s*Message not sent\b.*\bdraft restored\b""")

    /** muse's own screen says it did not take a message and put it back in its box. */
    fun museRestored(screen: String?): Boolean = screen != null && MUSE_RESTORED.containsMatchIn(forPhone(screen))

    /** What one read of the pane says about a message sent a moment ago. */
    fun verdict(sent: String, screen: String?, agent: String?, status: Status?): Verdict {
        if (screen.isNullOrBlank()) return Verdict.WAIT
        val phone = forPhone(screen)
        if (detectPrompt(phone, status == Status.NEEDS_YOU, agent) != null) return Verdict.BLOCKED
        if (showsQuestionDialog(phone)) return Verdict.BLOCKED
        if (usageScreenShown(agent, screen)) return Verdict.BLOCKED
        if (paneBoxEmpty(screen, agent, display = true)) return Verdict.EMPTY
        val draft = paneDraftOf(screen, agent) ?: return Verdict.WAIT
        if (!draft.bounded || draft.menu) return Verdict.BLOCKED
        if (!same(sent, draft.text)) return Verdict.OTHER_TEXT
        if (status != Status.IDLE && status != Status.DONE) return Verdict.WAIT
        if (draftSendBlock(draft, status, agent ?: "the agent", sent) != null) return Verdict.BLOCKED
        return Verdict.SUBMIT
    }

    /** One step of the watch, decided from each read in turn. */
    sealed class Step {
        object LookAgain : Step()
        /** Press Enter once, only while the box still shows exactly [boxText]. */
        data class Press(val boxText: String) : Step()
        data class Stop(val why: String) : Step()
    }

    /**
     * The watch's memory: Enter is pressed only after [STABLE_LOOKS] reads in a row showed the same
     * sent text with the agent idle, and at most once. Any other text, any dialog, or an empty box
     * ends it at once. With [awaitRestore] (muse) an empty box is watched on, and after one only
     * muse's own "draft restored" notice lets Enter go.
     */
    class Watch(private val sent: String, private val maxLooks: Int = MAX_LOOKS, private val awaitRestore: Boolean = false) {
        /** The box was seen empty since the send, so what is in it now is not simply left over. */
        var emptied = false
            private set
        private var looks = 0
        private var submitLooks = 0
        private var lastBox: String? = null
        var pressed = false
            private set

        fun next(verdict: Verdict, boxText: String?, restored: Boolean = false): Step {
            if (pressed) return Step.Stop("Enter was already pressed once")
            looks++
            when (verdict) {
                Verdict.EMPTY -> if (awaitRestore) { emptied = true; submitLooks = 0 } else return Step.Stop("the input box is empty")
                Verdict.OTHER_TEXT -> return Step.Stop("the input box holds other text")
                Verdict.BLOCKED -> return Step.Stop("a question or panel is open")
                Verdict.WAIT -> submitLooks = 0
                Verdict.SUBMIT -> if (!emptied || restored) {
                    submitLooks = if (boxText != null && boxText == lastBox) submitLooks + 1 else 1
                    lastBox = boxText
                    if (submitLooks >= STABLE_LOOKS && boxText != null && same(sent, boxText)) {
                        pressed = true
                        return Step.Press(boxText)
                    }
                }
            }
            return if (looks >= maxLooks) Step.Stop("still not settled after $looks looks") else Step.LookAgain
        }
    }

    fun recovering(agentName: String) =
        "Recovering: your message stayed in $agentName's input box, so HerdrDroid pressed Enter once."

    fun recovered(agentName: String) = "Recovered: your message to $agentName went in after a lost Enter."

    fun uncertain(agentName: String) =
        "Enter was pressed once on your message to $agentName, but the app could not see it go in. Check the agent before sending it again."

    fun exhausted(agentName: String, why: String) =
        "Your message is still in $agentName's input box ($why). Send draft sends it."

    fun cleared(agentName: String) =
        "Recovered: your message to $agentName stayed in the input box, so HerdrDroid cleared it."

    fun prefixLeft(agentName: String) =
        "The start of your message to $agentName is in its input box. HerdrDroid left it there in case you typed it; clear it in Terminal if not."

    fun partiallyCleared(agentName: String) =
        "Recovered: your message to $agentName stayed in the input box; HerdrDroid cleared what it could. Clear the rest in Terminal."

    /**
     * The box holds the sent text or its leading part. Only the whole text is ever cleared; a leading
     * part may be the user's own typing, so it is reported and left. Anything else is not this send's.
     */
    fun leftoverOf(sent: String, box: String?): Boolean {
        if (box.isNullOrBlank()) return false
        val a = squash(sent)
        val b = squash(box)
        return b.isNotEmpty() && (a == b || a.startsWith(b))
    }
}

/**
 * 2.2.15: a held message (an input line in use, a question open, the agent busy) is no longer given up
 * after one 2-minute window with "Tap Resend". It keeps waiting, more slowly, and goes the moment the
 * blocker clears. 2.2.32: it never gives up by itself; Remove ends it. Nothing was typed while held, so
 * waiting longer can never double a message.
 */
internal object HeldRearm {
    /** How often a held message is checked: every 2 s in the first 2-minute window, then every 5 s, and every 15 s after half an hour. */
    fun everyMs(round: Int): Long = if (round <= 1) 2_000L else if (round <= 15) 5_000L else 15_000L

    fun waitingNote(agentName: String, why: String) =
        "Waiting to deliver to $agentName: $why. It goes by itself as soon as that clears."
}

/**
 * 2.2.15: Hermes's chat reconnects by itself when its gateway connection drops, instead of waiting on
 * the Reconnect button. Reconnecting only reads (sign in, list, resume the shown conversation); it never
 * submits a message or answers a prompt.
 */
internal object AutoReconnect {
    /** Waits before each automatic try, in milliseconds. After the last one the Reconnect button is the way. */
    val PRODUCTION = listOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L, 60_000L, 60_000L)

    fun trying(attempt: Int, of: Int) = "Reconnecting to Hermes automatically (try $attempt of $of)."

    fun gaveUp(tries: Int, why: String?) =
        "Couldn't reconnect to Hermes after $tries automatic tries" + (why?.let { " ($it)" } ?: "") + ". Tap Reconnect to try again."
}
