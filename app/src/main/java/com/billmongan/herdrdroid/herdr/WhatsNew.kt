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
        "2.3.6",
        listOf(
            WhatsNewItem("Drag anywhere on a question to scroll the chat. Tap Show the whole question to read it in full.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Oh My Pi keeps the full command on the same approval card if the log is slow.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Each plugin has its own page for settings and server status.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Choose which panes to keep private when asking the coordinator for recommendations.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Each server remembers which plugins you turn on, even after an update.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("The coordinator sees the command in an open permission dialog and ignores notes above it.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("An answer to one command cannot carry over to a different command.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A recommendation waits only for the minute the coordinator is asked; after that the card says who holds it.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A recommendation the phone kept shows at once in Chat and Waiting on you, also after the app starts again.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A command echo, tool output or code is never shown as a question."),
            WhatsNewItem("After an agent restarts in the same tab, the chat follows the new session and the old one is not read as a question."),
            WhatsNewItem("A message's delivery is checked against the log the running agent writes, so a restart does not offer a resend.")
        ),
    ),
    WhatsNewVersion(
        "2.3.5",
        listOf(
            WhatsNewItem("After a connection drops, the app reconnects and sends queued messages when the agent is ready."),
            WhatsNewItem("A slow Android key store no longer freezes the screen while the app opens saved passwords, chats and drafts."),
            WhatsNewItem("A follow-up you send in Chat or Terminal waits until the open question closes.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("“Send all immediately” sends queued messages in order and stops if delivery is uncertain."),
            WhatsNewItem("The app checks the chat before retrying a queued command you may have run at the computer."),
            WhatsNewItem("If the choices move, your tap still follows the words you chose.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Install Coordinator recommendations to get suggestions while your phone is off.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Mark a fallback agent “Public work only” to keep the coordinator’s own questions away from it.", WhatsNewTarget.COORDINATOR),
            WhatsNewItem("Usage shows provider spending and each agent’s token totals for today and the last seven days.", WhatsNewTarget.USAGE),
            WhatsNewItem("Use “Find a setting” to open a setting that moved.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("You can send a masked crash report to the coordinator on a server you choose."),
            WhatsNewItem("Long sessions use less memory, and Android can give the app more memory when needed."),
        ),
    ),
    WhatsNewVersion(
        "2.3.4",
        listOf(
            WhatsNewItem("The coordinator recommends answers while it works too, and one button sends them all.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Choose when the coordinator is asked: always, only when it isn't busy, or never.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Your answer follows a question that was only drawn again.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("What you send no longer fails because the computer runs too many commands."),
            WhatsNewItem("Install can add what a plugin needs, such as Python, after one question.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Copy an approval code to another server, or use another server's code on a new one.", WhatsNewTarget.APPROVAL_CODE),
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
