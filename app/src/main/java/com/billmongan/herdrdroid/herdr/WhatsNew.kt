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
        "2.3.7",
        listOf(
            WhatsNewItem("An agent with a request in the approval queue, or a question in its message, stands under Needs you in the left menu."),
            WhatsNewItem("Keep ticking boxes on a question. They go to the agent in order, also while the server is busy.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The coordinator can recommend an answer on approvals too, once its plugin is updated.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Every place that counts what waits for you shows the same number.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Send an agent the same prompt again and again with the Loop plugin, until you or its limit stops it.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("The board shows what the next release still waits for."),
            WhatsNewItem("Buttons and names stay whole on small screens and with large text."),
            WhatsNewItem("A question keeps its card while its agent is asked for a recommendation.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A recommendation shows in Chat on the card it was made for, also when the command was first shown shortened.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The left menu counts the plugins with an update, and the Update button names both versions.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("The rows that open more lines stand out in Chat."),
            WhatsNewItem("A question an agent wrote for someone else makes no card for you."),
        ),
    ),
    WhatsNewVersion(
        "2.3.6",
        listOf(
            WhatsNewItem("Tap an answer and it says Sending, then Sent, while the app checks it in the background.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A question you answer elsewhere leaves the chat and Waiting on you together.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Drag anywhere on a question to scroll the chat. Tap Show the whole question to read it in full.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Switching servers opens the last pane at once. Messages wait until the server confirms who is in it."),
            WhatsNewItem("Drafts send by themselves. Long-press a waiting message to send it now, change it or remove it."),
            WhatsNewItem("Recommendations show at once, also after the app starts again, and only for the exact question they were made for.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Choose which panes to keep private from the coordinator, or turn recommendations off.", WhatsNewTarget.ADVICE),
            WhatsNewItem("Each plugin has its own page, and each server remembers which plugins you turn on.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Command output, code and old sessions are no longer shown as questions."),
            WhatsNewItem("More approvals work in Chat: long Hermes commands, new files in Antigravity, single checkboxes in Claude and Oh My Pi.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("The app checks the running agent's own log before it offers to send a message again."),
            WhatsNewItem("The app asks your servers for less when nothing is new."),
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
