package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.pluginChecks

/** 2.3.5: the pages of settings. Those not [inSettings] have an entry in the left menu, or a gear on their screen. */
enum class SettingsPart(val title: String, internal val inSettings: Boolean = false) {
    APPEARANCE("Appearance", true), LOCK("App lock", true), CHATS("Chats", true), UPDATES("Updates", true),
    VOICE("Voice Control"), NOTIFICATIONS("Notifications"), DIAGNOSTICS("Diagnostics"), TIMED("Timed default"),
}

/** Opens a page of settings from its top. Back returns to the screen that shows now. */
internal fun AppViewModel.openPart(part: SettingsPart) {
    pagePlaces.remove(part.name)
    screen = Screen.Part(part, screen)
}

/** Usage and Coordinator go Back to the main screen, except when [openFrom] led there. */
internal fun AppViewModel.openFrom(target: Screen) {
    cameFrom += target to screen
    screen = target
}

internal fun AppViewModel.leavePage() {
    val from = cameFrom.lastOrNull()?.takeIf { it.first == screen }?.second
    cameFrom = cameFrom.dropLast(1)
    if (from != null) screen = from else goHome()
}

/** Whether Back leads from here to [page], or this is that page. */
internal fun Screen.leadsBackTo(page: Screen): Boolean = this == page || when (this) {
    is Screen.Plugins -> back.leadsBackTo(page)
    is Screen.Plugin -> back.leadsBackTo(page)
    is Screen.Settings -> back.leadsBackTo(page)
    is Screen.Part -> back.leadsBackTo(page)
    else -> false
}

/** 2.3.6: the plugin's own page, back to where the user came from. [server]: the server a card came from. */
internal fun AppViewModel.openPlugin(plugin: AppPlugin, server: String? = null) {
    pagePlaces.remove("plugin-${plugin.key}")
    seek = null
    screen = Screen.Plugin(plugin.key, server, screen)
}

/** 2.3.6: the plugin's own page from the Plugins list, which stays behind Back. */
internal fun AppViewModel.showPlugin(plugin: AppPlugin) = openPlugin(plugin)

/** What is set in a section now, for its row in the list. */
internal fun AppViewModel.settingsSummary(part: SettingsPart): String = when (part) {
    SettingsPart.APPEARANCE -> listOf(themeMode.label, if (Palette.dark) darkPalette.label else lightPalette.label, readingFont.label).joinToString(" · ")
    SettingsPart.LOCK -> if (appLock) "Asks for your fingerprint" else "Off"
    SettingsPart.CHATS -> listOf(savedMessages.all.size.let { if (it == 1) "1 saved message" else "$it saved messages" },
        // Commas, not " · ": the note is one line at 13 sp, and at 320 dp " · " broke a part word by word ("checkpoints / on").
        if (turnProofs.on) "proof on" else "proof off", if (undoHere.on) "checkpoints on" else "checkpoints off",
        if (stuckDrafts.on) "stuck drafts sent" else "stuck drafts kept").joinToString(", ")
    SettingsPart.UPDATES -> "HerdrDroid ${BuildConfig.VERSION_NAME}" + if (updates.newer != null || pluginChecks.updates.ready.isNotEmpty()) " · update available" else ""
    else -> ""
}

/** One setting that the search finds: [where] it is, and what opens it. [seek]: the part of that screen to scroll to. */
internal data class SettingEntry(val label: String, val where: String, val words: String = "", val part: SettingsPart? = null, val seek: String? = null, val plugin: AppPlugin? = null)

internal const val SEEK_USAGE = "usage-alerts"
internal const val SEEK_CONNECTION = "connection"
internal const val SEEK_ADVICE = "coordinator-advice"
internal const val SEEK_PAUSE = "message-pause"
internal const val SEEK_MESSAGING = "agent-messaging"

/** Every setting of the app, by the words on its own screen. */
internal val SETTINGS_INDEX: List<SettingEntry> = buildList {
    fun part(part: SettingsPart, vararg labels: Pair<String, String>) = labels.forEach { (label, words) -> add(SettingEntry(label, part.title, words, part = part)) }
    part(SettingsPart.APPEARANCE, "Theme" to "dark light colour color look", "Palette" to "dark light colour color", "Reading font" to "text letters")
    part(SettingsPart.LOCK, "Ask for my fingerprint when HerdrDroid opens" to "security unlock")
    part(SettingsPart.CHATS, "Saved messages" to "snippets", "Show proof under a finished turn" to "tests commits", "Make a checkpoint before each message" to "undo git", "Send stuck drafts" to "typed unsent draft")
    part(SettingsPart.UPDATES, "Check for updates on launch" to "new version plugins", "What's new" to "changes version")
    part(SettingsPart.NOTIFICATIONS, "Tell me when an agent needs me" to "alerts sound watching battery", "Watch my other servers too" to "alerts",
        "Morning summary" to "daily", "Quiet hours" to "night sound silent days")
    part(SettingsPart.VOICE, "Voice Control" to "speak microphone hands-free", "Voice audio route" to "bluetooth speaker", "Voice commands" to "speak help")
    part(SettingsPart.DIAGNOSTICS, "Reports" to "failure problem", "Crash reports" to "freeze", "Agent debug tools" to "bundle export pane screen reads", "Connection log" to "ssh copy save clear", "Bench mode" to "release checks")
    part(SettingsPart.TIMED, "Pick a reversible recommended option after a wait" to "automatic answer minutes")
    add(SettingEntry("Tell me when a limit passes 80% or 95%, or resets", "Usage", "quota alerts notifications", seek = SEEK_USAGE))
    add(SettingEntry("Keep connected in the background", "Servers", "connection battery", seek = SEEK_CONNECTION))
    add(SettingEntry("Clear cache", "Servers", "cached chats storage", seek = SEEK_CONNECTION))
    add(SettingEntry("Ask the coordinator for a recommendation", "Coordinator recommendations", "advice always idle never", plugin = AppPlugin.ADVICE))
    add(SettingEntry("Private panes", "Coordinator recommendations", "privacy names", plugin = AppPlugin.ADVICE))
    add(SettingEntry("Pause messages", "Coordinator", "quiet hold 15 minutes automatic", seek = SEEK_PAUSE))
    add(SettingEntry("Agent cross-server messaging", "Plugins", "agents other servers", seek = SEEK_MESSAGING))
    add(SettingEntry("Ask before delivering agent messages", "Plugins", "agents other servers confirm", seek = SEEK_MESSAGING))
    add(SettingEntry("Tell agents about cross-server messaging", "Plugins", "notice", seek = SEEK_MESSAGING))
    add(SettingEntry("Tell agents how you answer", "Plugins", "notice approvals questions", plugin = AppPlugin.APPROVALS))
    add(SettingEntry("Approval code", "Plugins", "authenticator totp six digits key", plugin = AppPlugin.APPROVAL_CODE))
    add(SettingEntry("Run as me", "Plugins", "commands code", plugin = AppPlugin.APPROVAL_CODE))
}

internal fun findSettings(text: String): List<SettingEntry> {
    val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
    return SETTINGS_INDEX.filter { e -> val all = "${e.label} ${e.where} ${e.words}".lowercase(); words.all { it in all } }
}

internal fun AppViewModel.openSetting(e: SettingEntry) {
    seek = e.seek
    when {
        e.part != null -> openPart(e.part)
        e.where == "Usage" -> openFrom(Screen.Usage)
        e.where == "Servers" -> openServers()
        e.where == "Coordinator" -> openFrom(Screen.Cogload)
        else -> if (e.plugin != null) showPlugin(e.plugin) else screen = Screen.Plugins(screen)
    }
}

/** The agent whose chat was open before the pages of settings that lead here. */
internal tailrec fun Screen.agentBehind(): String? = when (this) {
    is Screen.Agent -> paneId
    is Screen.Settings -> back.agentBehind()
    is Screen.Part -> back.agentBehind()
    is Screen.Plugin -> back.agentBehind()
    else -> null
}

/** 2.3.6: the recommendations are the ADVICE plugin's settings, so a card or a bar opens its page. */
internal fun AppViewModel.openAdviceSettings(server: String? = null) = openPlugin(AppPlugin.ADVICE, server)
