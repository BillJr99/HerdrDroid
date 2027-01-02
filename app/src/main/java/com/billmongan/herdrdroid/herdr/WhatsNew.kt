package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.AppPrefs

/** A feature a What's new button can open. The label is what the button says. */
enum class WhatsNewTarget(val label: String) {
    QUESTIONS("Waiting on you"),
    USAGE("Usage"),
    PLUGINS("Plugins"),
    ADVICE("Coordinator recommendations"),
    APPROVAL_CODE("Approval code"),
    SETTINGS("Settings"),
    COORDINATOR("Coordinator"),
}

/** One line of a version's list. [target] is null when the feature has no screen to open. */
data class WhatsNewItem(val text: String, val target: WhatsNewTarget? = null)

/** One version's What's new list. Newest version first in [WHAT_NEW]. */
data class WhatsNewVersion(val version: String, val items: List<WhatsNewItem>)

/**
 * The What's new list, newest version first, at most the last three versions. Each item is one short
 * sentence; [WhatsNewItem.target] names the screen its button opens, or is null for none.
 */
val WHAT_NEW: List<WhatsNewVersion> = listOf(
    WhatsNewVersion(
        "2.3.24",
        listOf(
            WhatsNewItem("Answer queued server questions one card at a time in Waiting on you, or tap Answer later to keep your draft.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Install the Questions plugin to queue Claude questions on the server and deliver each answer once.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Confirm selected approvals with one six-digit code per server on servers that support batch codes.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Answer long written summaries with numbered decisions on a card, ticking individual items or tapping Yes or No.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Keep OpenCode permission recommendations visible when the side panel wraps the command.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Show Hermes replies that arrive whole in message.complete without earlier deltas."),
            WhatsNewItem("Ask for a recommendation again until a usable answer comes.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Ordinary commands are no longer hidden from the coordinator; only the secret part is masked.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Show the coordinator's whole recommendation on a card, not only the first line.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Let a running command's note leave its card by itself once the command starts."),
            WhatsNewItem("See a working pace for every agent by month, not only Claude and Codex.", WhatsNewTarget.USAGE),
            WhatsNewItem("Install the app's plugins from the Plugins screen, with no Manage step.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Approve a command with a hidden part by entering the code on the card.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Send a batch of answers with one code, and send a no with no code.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Queue new questions on the server by themselves once the Questions plugin is installed.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Keep usage readings with relative reset labels merged under one account.", WhatsNewTarget.USAGE),
            WhatsNewItem("See the open question in Chat even while the conversation reloads."),
            WhatsNewItem("Stop Kiro's own working line reading as a draft in its pane."),
            WhatsNewItem("Stop Oh My Pi's shake meter and grey suggestion reading as a draft."),
            WhatsNewItem("Copy the text on the Draft in the pane card to the clipboard."),
            WhatsNewItem("See a question once in Waiting for you."),
            WhatsNewItem("Next and Submit keep their names while your ticks are sent, and a second tap no longer cancels them."),
            WhatsNewItem("A question card stays until you answer it from the card, and the agent asking the same question again is still the same card."),
        ),
    ),
    WhatsNewVersion(
        "2.3.23",
        listOf(
            WhatsNewItem("See the agent’s suggested choice while you wait for the coordinator’s recommendation.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Check each question on a card for a recommendation or a reason it was skipped.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("See your answer confirmed or the next question sooner.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("After you tap Run, see why a command is waiting or cancel it in Chat."),
            WhatsNewItem("Answer a confirmed Hermes request while other conversations load.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Find the latest open Hermes Telegram request even after new messages arrive.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Review a held key or paste in Terminal if the question changes."),
        ),
    ),
    WhatsNewVersion(
        "2.3.22",
        listOf(
            WhatsNewItem("See pending approvals while the app checks Chat cards.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("See which panes need you before their questions load.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Keep queued messages with the same agent session when it changes folders."),
        ),
    ),
)

/** The entry whose major.minor.patch equals [version]'s, or null when there is none. */
fun whatsNewEntry(version: String): WhatsNewVersion? {
    val have = versionParts(version) ?: return null
    return WHAT_NEW.firstOrNull { versionParts(it.version) == have }
}

/** Every target a button can open, for the test that each one exists. */
fun whatsNewTargets(): List<WhatsNewTarget> = WHAT_NEW.flatMap { it.items }.mapNotNull { it.target }.distinct()

private fun versionParts(version: String): List<Int>? {
    val parts = version.split('.', '-', '+')
    if (parts.size < 3) return null
    val nums = parts.take(3).map { it.toIntOrNull() ?: return null }
    return nums
}

/** Seen and offer state, stored on the phone. [firstVersion] is the version first installed. */
class WhatsNewStore(private val prefs: AppPrefs) {

    /**
     * Call once at start. [updated] is Android's own firstInstallTime != lastUpdateTime: when the
     * first-version mark is missing (a 2.3.1 install upgrading from 2.3.0), an update offers and a
     * new install does not.
     */
    fun start(version: String, updated: Boolean): Boolean {
        if (prefs.whatsNewFirstVersion == null) {
            prefs.whatsNewFirstVersion = if (updated) "" else version
        }
        return shouldOffer(version)
    }

    /** An update offers once per version: not on a first install, not again once seen, and only when
     * the version has an entry in [WHAT_NEW]. */
    fun shouldOffer(version: String): Boolean {
        val first = prefs.whatsNewFirstVersion ?: return false
        if (first == version) return false
        if (version in prefs.whatsNewSeen) return false
        return whatsNewEntry(version) != null
    }

    /** The user closed the line or opened the page: this version is seen for good. */
    fun markSeen(version: String) {
        prefs.whatsNewSeen = prefs.whatsNewSeen + version
    }
}
