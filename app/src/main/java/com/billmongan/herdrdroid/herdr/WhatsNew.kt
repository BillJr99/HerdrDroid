package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.BuildConfig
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
        "2.3.1",
        listOf(
            WhatsNewItem(
                "The coordinator can advise on an open question, in chat and in Waiting on you.",
                WhatsNewTarget.QUESTIONS,
            ),
        ),
    ),
    WhatsNewVersion(
        "2.3.0",
        listOf(
            WhatsNewItem("Everything that waits on you is on one page.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Usage covers every server and every account.", WhatsNewTarget.USAGE),
            WhatsNewItem("Plugins install, update and remove on each server.", WhatsNewTarget.PLUGINS),
            WhatsNewItem("Run as me runs a command with your own login.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("The coordinator recommends an answer to an approval.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Question cards appear sooner."),
        ),
    ),
    WhatsNewVersion(
        "2.2.33",
        listOf(
            WhatsNewItem("The home-screen widget covers every server.", WhatsNewTarget.QUESTIONS),
            WhatsNewItem("Saved messages replace snippets."),
            WhatsNewItem("While you were away sums up what finished."),
            WhatsNewItem("Change an agent's mode while it works."),
            WhatsNewItem("Report this opens a report from a note.", WhatsNewTarget.SETTINGS),
            WhatsNewItem("Quiet hours and fewer sounds.", WhatsNewTarget.SETTINGS),
        ),
    ),
)

/** The entry whose major.minor.patch equals [version]'s, or null when there is none. */
fun whatsNewEntry(version: String): WhatsNewVersion? {
    val have = versionParts(version) ?: return null
    return WHAT_NEW.firstOrNull { versionParts(it.version) == have }
}

/** True when [version] has an entry, for the test that guards a new versionName. */
fun hasWhatsNew(version: String): Boolean = whatsNewEntry(version) != null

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

    /** Call once at start: records a first install, then says whether [version] should be offered. */
    fun start(version: String): Boolean {
        if (prefs.whatsNewFirstVersion == null) prefs.whatsNewFirstVersion = version
        return shouldOffer(version)
    }

    /** An update offers once per version: not on a first install, not again once seen. */
    fun shouldOffer(version: String): Boolean {
        val first = prefs.whatsNewFirstVersion ?: return false
        if (first == version) return false
        return version !in prefs.whatsNewSeen
    }

    /** The user closed the line or opened the page: this version is seen for good. */
    fun markSeen(version: String) {
        prefs.whatsNewSeen = prefs.whatsNewSeen + version
    }

    /** For tests. */
    fun seen(): Set<String> = prefs.whatsNewSeen

    /** The version this install first ran, for tests. */
    fun firstVersion(): String? = prefs.whatsNewFirstVersion

    companion object {
        /** The version the app is running, for tests and the default offer. */
        val current: String get() = BuildConfig.VERSION_NAME
    }
}
