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
        "2.3.13",
        listOf(
            WhatsNewItem("Usage and the agent menu restart each quota’s pace line after an early refill.", WhatsNewTarget.USAGE),
        ),
    ),
    WhatsNewVersion(
        "2.3.12",
        listOf(
            WhatsNewItem("Muse shows five-hour and weekly pace from each allowance’s next reset.", WhatsNewTarget.USAGE),
            WhatsNewItem("The agent menu shows Agy quota for the active model even when the footer includes an approval mode.", WhatsNewTarget.USAGE),
        ),
    ),
    WhatsNewVersion(
        "2.3.11",
        listOf(
            WhatsNewItem("Check each quota window for the active model. Its pace follows the next reset.", WhatsNewTarget.USAGE),
            WhatsNewItem("Read queued choices while the app checks the question. A green mark identifies a verified recommendation.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Manage plugins beside each server’s status and find settings by server.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Agent messaging now has its own page in Settings.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("The Board chart shows unfinished work. Find the release dashboard in the left menu."),
            WhatsNewItem("Send a secret shows the saved path and delivery status in the destination chat, including Hermes (Telegram)."),
            WhatsNewItem("Send keeps its label and the options arrow sits on the right."),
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
