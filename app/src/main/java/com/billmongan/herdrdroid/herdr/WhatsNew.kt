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
        "2.3.10",
        listOf(
            WhatsNewItem("Update Coordinator recommendations to 1.5.0 to skip the previous coordinator after a handoff.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Each server can answer simple preferences or approve a command once after a wait. Both switches start off and need separate confirmation.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("The agent menu shows the number of a pending Hermes Telegram approval or question.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The agent menu clears the Muse question badge when either empty prompt marker appears and no dialog is open."),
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
    WhatsNewVersion(
        "2.3.8",
        listOf(
            WhatsNewItem("Waiting on you shows known questions right away and checks every server for open approvals.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("When Codex queues several questions, each card shows its number, answers and Skip button.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A long question opens at its answers. Scroll up to read it from the first line.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A typed answer goes out once, also when the question seems to change on the way.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Add a note to the option you pick on Claude, Codex and Muse questions.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("An approval that shows in Hermes and in Hermes Telegram makes one card.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Attach, upload and download files over 50 MB."),
            WhatsNewItem("The coordinator can recommend an answer in more places, once its plugin is updated.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Search chats also finds messages in earlier sessions."),
            WhatsNewItem("Tap an agent's token count to see what fills its memory. Usage shows estimates between two checks.", WhatsNewTarget.USAGE),
            WhatsNewItem("Send a report to the coordinator, or save it on the phone."),
            WhatsNewItem("Long-press a message to copy, share, quote or hear it."),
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
