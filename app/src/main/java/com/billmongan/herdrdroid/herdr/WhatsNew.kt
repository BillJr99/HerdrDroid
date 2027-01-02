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
        "2.3.25",
        listOf(
            WhatsNewItem("Get recommendations on the coordinator's own questions.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Update the Approval queue plugin without losing pending requests.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Move through Claude’s questions and pick answers while the terminal catches up.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("See Claude’s queue in chat. Send immediately tries to move a running command to the background first.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Tap a sent message in chat to read it. Cross-server messages show a card only when you need to act.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Closed questions leave no bar. Keep your unsent answer as a draft.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("See one question card even when the choices have scrolled off the screen.", WhatsNewTarget.QUESTIONS),
        ),
    ),
    WhatsNewVersion(
        "2.3.24",
        listOf(
            WhatsNewItem("A question card stays until you answer it from the card or dismiss it, and comes back if the answer could not go.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Install the Questions plugin and new questions queue on the server, each answered once.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Answer queued questions one card at a time, or tap Answer later to keep your draft.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Send a batch of approvals with one six-digit code per server; a no needs no code.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Approve a command with a hidden part by entering the code on the card.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Typed answers go out at once, and Next and Submit keep their names while your ticks are sent.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Answer long summaries with numbered decisions on a card, by item or with Yes or No.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("See a question once in Waiting for you, and in Chat even while the conversation reloads.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Read the coordinator's whole recommendation; it is asked for again until a usable answer comes, and only the secret part of a command is masked.", WhatsNewTarget.ADVICE),
            WhatsNewItem("See a working pace for every agent, not only Claude and Codex.", WhatsNewTarget.USAGE),
            WhatsNewItem("Install the app's plugins from the Plugins screen, with no Manage step.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Copy the text on the Draft in the pane card; Kiro's and Oh My Pi's own lines no longer show as drafts."),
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
