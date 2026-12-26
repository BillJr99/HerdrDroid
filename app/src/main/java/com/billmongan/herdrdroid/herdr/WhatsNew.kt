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
        "2.3.6",
        listOf(
            WhatsNewItem("A drag anywhere on a question card, the text included, scrolls the chat.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("A long question shows its end by the answers and opens in place with one line.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Code boxes and command cards open the same way; sideways scrolling stays."),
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
            WhatsNewItem("Install Coordinator recommendations to get suggestions while your phone is off.", WhatsNewTarget.PLUGINS),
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
            WhatsNewItem("Choose when the coordinator is asked: always, only when it isn't busy, or never.", WhatsNewTarget.COORDINATOR),
            WhatsNewItem("Your answer follows a question that was only drawn again.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("What you send no longer fails because the computer runs too many commands."),
            WhatsNewItem("Install can add what a plugin needs, such as Python, after one question.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Copy an approval code to another server, or use another server's code on a new one.", WhatsNewTarget.PLUGINS),
        ),
    ),
)
