package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.AppPrefs

/** A feature a What's new button can open. The label is what the button says. */
enum class WhatsNewTarget(val label: String) {
    QUESTIONS("Waiting on you"),
    USAGE("Usage"),
    PLUGINS("Plugins"),
    SETTINGS("Settings"),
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
        "2.3.2",
        listOf(
            WhatsNewItem("Answer everything at once with what the coordinator recommends.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Run and Approve work at any time, and long commands scroll inside their card.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Plugins shows every server at once and offers updates.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("One approval code can serve several servers.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Crash reports stay on the phone, and you can post one to GitHub after you check it.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("Summary, in the left menu, shows what waits, what is stuck and what finished."),
            WhatsNewItem("New task starts an agent on a goal in its own working copy."),
            WhatsNewItem("Ask two agents the same question and compare their answers."),
            WhatsNewItem("Quota limit stops a task after its share of the quota."),
            WhatsNewItem("Pull request shows checks and comments, and can merge."),
            WhatsNewItem("Terminal view keeps the rows that scrolled away."),
            WhatsNewItem("Turning the phone keeps what you typed."),
        ),
    ),
    WhatsNewVersion(
        "2.3.1",
        listOf(
            WhatsNewItem("One tap on Approve is enough, and question cards no longer move sideways.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Put a question aside with Remind me later.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The coordinator can suggest an answer to an open question.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Set up your approval code and Run as me under Plugins, with a QR code to scan.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("A server with no approval queue can install one under Plugins.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Set usage limits yourself, and see estimates and OpenCode's spending.", WhatsNewTarget.USAGE),
            WhatsNewItem("See what an agent changed, and comment on the lines."),
            WhatsNewItem("Undo to here brings an agent's files back to before a message."),
            WhatsNewItem("Ask another agent to check finished work with Challenge this."),
            WhatsNewItem("Search every chat on every server at once."),
            WhatsNewItem("Pin agents to the top. A chat opens at the first new message."),
            WhatsNewItem("While you were away and Your answers have pages of their own."),
        ),
    ),
    WhatsNewVersion(
        "2.3.0",
        listOf(
            WhatsNewItem("Everything that waits on you is on one page.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Usage covers every server and every account.", WhatsNewTarget.USAGE),
            WhatsNewItem("Plugins install, update and remove on each server.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Run as me runs a command with your own login.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("The coordinator recommends an answer to an approval.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Question cards appear sooner."),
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
