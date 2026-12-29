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
    WhatsNewVersion(
        "2.3.10",
        listOf(
            WhatsNewItem("Review three assignments before starting a split task with one board card per agent."),
            WhatsNewItem("See changed cards in Summary and check builds by repository in the release dashboard."),
            WhatsNewItem("Waiting on you refreshes faster and prioritizes questions that block several agents.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Draft later answers and send each one when its step goes live.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Read Hermes Telegram questions inline and use Other for text-only Codex answers.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Muse clears stale badges and OMP’s own checks no longer appear as questions."),
            WhatsNewItem("Check the destination before sending and use delivery history to review offline messages and retries."),
            WhatsNewItem("Update Coordinator recommendations to 1.5.0 for handoffs and Loop to 1.1.0 for worker recovery.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Automatic preferences and one-time command approvals are separate choices, both off by default.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Change plugin settings or remove a plugin on one server at a time.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Compare quota use with elapsed time and choose your currency and date order.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("Compatible updates can download a smaller patch."),
        ),
    ),
    WhatsNewVersion(
        "2.3.9",
        listOf(
            WhatsNewItem("Cards close as soon as you answer and return if delivery fails or needs checking.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Hermes approvals stay visible with long session titles.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The agent menu clears the Muse question badge when the input box is empty and no dialog is open."),
            WhatsNewItem("If Agy redraws an edit before your tap goes through, the app checks the edit again.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Open Waiting on you to answer or skip queued Codex questions one at a time.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Tap Send once if the same Codex question opens while you type.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Tap Approve or Deny when the approval terminal asks for your decision.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The Agents list and left menu show quota pace even during a hold.", WhatsNewTarget.USAGE),
            WhatsNewItem("Agy model names omit task counts and OpenCode no longer labels llmproxy routes as local."),
            WhatsNewItem("The server checks visible panes together for new questions every two seconds."),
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
