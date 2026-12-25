package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.AppPrefs

/** A feature a What's new button can open. The label is what the button says. */
enum class WhatsNewTarget(val label: String) {
    QUESTIONS("Waiting on you"),
    USAGE("Usage"),
    PLUGINS("Plugins"),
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
        "2.3.5",
        listOf(
            WhatsNewItem("Install Coordinator recommendations to get suggestions while your phone is off.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Usage shows more providers: subscriptions, money spent and traffic.", WhatsNewTarget.USAGE),
            WhatsNewItem("Usage prices each model from one table with its date, beside the tokens.", WhatsNewTarget.USAGE),
            WhatsNewItem("The limit line says on pace, above pace or at the limit, from the part of the window gone.", WhatsNewTarget.USAGE),
            WhatsNewItem("A shorter left menu, and Settings as a list with a search. Your choices stay.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("Plugins fold, and one check looks for updates on all servers.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("All settings of the coordinator are on its own screen.", WhatsNewTarget.COORDINATOR),
            WhatsNewItem("A tapped answer is found by its words, also when the list of answers changed.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Question cards stay still while the agent works, in the chat and in the list.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The app no longer freezes when the phone is slow to open saved passwords, chats and drafts."),
            WhatsNewItem("Public work only keeps the coordinator's own questions away from an agent you mark.", WhatsNewTarget.COORDINATOR),
            WhatsNewItem("Search chats finds words in all chats, the open one first. Pull request is gone from the menu."),
        ),
    ),
    WhatsNewVersion(
        "2.3.4",
        listOf(
            WhatsNewItem("The coordinator recommends answers while it works too, and one button sends them all.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Choose when the coordinator is asked: always, only when it isn't busy, or never.", WhatsNewTarget.COORDINATOR),
            WhatsNewItem("Your answer follows a question that was only drawn again.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("What you send no longer fails because the computer runs too many commands."),
            WhatsNewItem("Install can add what a plugin needs, such as Python, after one question.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Copy an approval code to another server, or use another server's code on a new one.", WhatsNewTarget.PLUGINS),
        ),
    ),
    WhatsNewVersion(
        "2.3.3",
        listOf(
            WhatsNewItem("Fixed a crash when an agent has used up its quota."),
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
