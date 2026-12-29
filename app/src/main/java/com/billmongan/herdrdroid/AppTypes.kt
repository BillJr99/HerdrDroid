package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PastSession
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.store.Server

// Moved out of AppViewModel.kt (2.2.15) to keep that file under its size budget: the app's screens,
// link states and the view model's shared notes and small types, unchanged.

sealed interface Screen {
    data object Servers : Screen
    /** Add or edit a server; a new one can start with an address and name found on the network. */
    data class EditServer(val server: Server?, val prefillHost: String? = null, val prefillName: String? = null) : Screen
    data object Tabs : Screen
    /**
     * 2.2.7: the main screen with no agent open: the chat's place, with the left drawer of every
     * pane, when no server is open or none of its agents is remembered. Back from the server list
     * comes here rather than leaving the app.
     */
    data object Home : Screen
    data class Agent(val paneId: String) : Screen
    data class Settings(val back: Screen) : Screen
    /** 2.3.5: one page of settings: a section of Settings, or a page that the left menu opens. */
    data class Part(val part: com.billmongan.herdrdroid.ui.SettingsPart, val back: Screen) : Screen
    /** 2.2.33: the plugins of each server with their settings, and agent messaging. 2.3.6: the short list. */
    data class Plugins(val back: Screen) : Screen
    /**
     * 2.3.6: one plugin's own page. [plugin] is the plugin's key (the enum is internal, so the screen names it by
     * key). [server] is the server a card or a bar came from, when the page was opened for one of them; null is
     * every server. [back] is where Back returns.
     */
    data class Plugin(val plugin: String, val server: String?, val back: Screen) : Screen
    data class Files(val path: String, val back: Screen) : Screen
    /** 2.3.2: the Summary page, which was "While you were away" (2.3.1). */
    data class Away(val back: Screen) : Screen
    /**
     * What runs under a pane: processes, subagents and background tasks. With [kind] "sub" or
     * "task", one subagent's conversation or one task's output ([file]), read-only.
     */
    data class Work(val paneId: String, val kind: String? = null, val file: String? = null, val title: String? = null) : Screen
    /** 2.3.1: what changed in the folder of the agent in [paneId]; with [file] set, the lines of that one. */
    data class Changes(val paneId: String, val file: com.billmongan.herdrdroid.herdr.ChangedFile? = null) : Screen
    /** 2.3.1: a second agent checks what the agent in [paneId] did. */
    /** [ask]: "Done when..." is asked for first. */
    data class Challenge(val paneId: String, val ask: Boolean = false, val workId: String? = null) : Screen
    /** hd232-ask-two: ask two agents the same question and compare their answers side by side. */
    data object AskTwo : Screen
    /** Search every agent's past conversations on this server. */
    data object Search : Screen
    /** 2.3.1: "Search chats", the current chat of every agent on every server. */
    data object SearchAll : Screen
    /** Every agent's usage on this server, with a week of history. */
    data object Usage : Screen
    /** The pane's past sessions; with [session] set, that one session, read-only. */
    data class History(val paneId: String, val session: PastSession? = null) : Screen
    /** 2.2.8: every open question on the servers the app can see, with its answers ([com.billmongan.herdrdroid.ui.QuestionsScreen]). */
    data object Questions : Screen
    data object Board : Screen
    /** 2.2.15: coordinator inbox, queue, health, needs-you and the board summary. */
    data object Cogload : Screen
    /** 2.2.17: the hidden parser self-check (tap the version row seven times in Settings, Updates), read-only. */
    data class ParserSelfCheck(val back: Screen) : Screen
    /** 2.2.20: the manual phone bench checks under Diagnostics. */
    data class Bench(val back: Screen) : Screen
    /** 2.3.1: what is new in the last three versions. */
    data object WhatsNew : Screen
}

/**
 * 2.3.10 (hd2310-navigation): the key a screen's saved state is kept under while another screen is
 * up. It names the screen, the open server and the pane it belongs to, so coming back from a
 * detail page restores what was left there, and a switch of server or pane never shows another
 * one's scroll, filter or draft. Lengths keep the parts apart even when an id itself has a "|".
 */
internal fun Screen.navigationKey(server: String?): String {
    fun enc(s: String?) = "${s?.length ?: 0}:${s.orEmpty()}"
    return when (this) {
        Screen.Servers -> "servers"
        is Screen.EditServer -> "edit|${enc(this.server?.id)}|${enc(prefillHost)}|${enc(prefillName)}"
        Screen.Tabs -> "tabs|${enc(server)}"
        Screen.Home -> "home|${enc(server)}"
        is Screen.Agent -> "agent|${enc(server)}|${enc(paneId)}"
        is Screen.Settings -> "settings|${back.navigationKey(server)}"
        is Screen.Part -> "part|${part.name}|${back.navigationKey(server)}"
        is Screen.Plugins -> "plugins|${back.navigationKey(server)}"
        is Screen.Plugin -> "plugin|$plugin|${enc(this.server)}|${back.navigationKey(server)}"
        is Screen.Files -> "files|${enc(path)}|${back.navigationKey(server)}"
        Screen.Away -> "away|${back.navigationKey(server)}"
        is Screen.Work -> "work|${enc(server)}|${enc(paneId)}|${enc(kind)}|${enc(file)}"
        is Screen.Changes -> "changes|${enc(server)}|${enc(paneId)}|${enc(file?.key)}"
        Screen.Challenge -> "challenge|${enc(server)}|${enc(paneId)}|$ask|${enc(workId)}"
        Screen.AskTwo -> "asktwo|${enc(server)}"
        Screen.Search -> "search|${enc(server)}"
        Screen.SearchAll -> "searchall|${enc(server)}"
        Screen.Usage -> "usage|${enc(server)}"
        is Screen.History -> "history|${enc(server)}|${enc(paneId)}|${enc(session?.ref)}"
        Screen.Questions -> "questions"
        Screen.Board -> "board|${enc(server)}"
        Screen.Cogload -> "cogload|${enc(server)}"
        is Screen.ParserSelfCheck -> "parser|${back.navigationKey(server)}"
        is Screen.Bench -> "bench|${back.navigationKey(server)}"
        Screen.WhatsNew -> "whatsnew"
        else -> "screen|${javaClass.simpleName}"
    }
}

/** Whether the open pane's conversation comes from the agent's own log (ON) or its screen (OFF). */
enum class TranscriptMode { UNKNOWN, ON, OFF }

/** The state of the SSH link while a server is open. Only OFFLINE is shown as a problem. */
enum class Link { CONNECTED, RECONNECTING, OFFLINE }

data class PendingHostKey(val server: Server, val password: String?, val remember: Boolean, val fingerprint: String)

/**
 * 2.2.7: how unsent drafts are sealed on the phone: the chats' Keystore key, bound to its own
 * associated data. A seam for tests, where the Android Keystore is not there.
 */
internal object DraftSeal {
    private val AAD = "herdrdroid-composer-drafts".toByteArray()
    @Volatile var seal: (ByteArray) -> ByteArray = { com.billmongan.herdrdroid.store.ChatVault.seal(it, AAD) }
    @Volatile var open: (ByteArray) -> ByteArray = { com.billmongan.herdrdroid.store.ChatVault.open(it, AAD) }
}

/** 2.2.7: the toast the first time a server's card answers fall back to the shell check. */
internal fun shellCheckToast(serverLabel: String) = "python3 isn't on $serverLabel, so answers are checked with the shell version."

/** 2.2.8: the note when a message queued behind a question finds another occupant in the pane. */
internal const val QUEUED_OCCUPANT_CHANGED = "Not sent: another agent or session is in that pane now. Your message is back in the message box."

/** 2.2.8: a held bound message's last look before the write found another occupant; nothing was typed. */
internal class BoundOccupantChanged : Exception("the pane changed")

/** The session tapped in the Hermes menu is gone. [rows] is the list just read, so the dialog can show it without another read. */
internal class HermesSessionGone(message: String, val rows: List<PastSession>) : IllegalStateException(message)

/** 2.2.8: why a bound send that failed after its write began is kept, not sent again by itself. */
internal const val MAY_HAVE_SENT = "it may have reached the agent; check the agent before sending it again"

/** 2.2.8: an answer refused before anything was sent because another agent or session is in the pane. */
internal const val OCCUPANT_REFUSAL = "Not sent. Another agent or session is in this pane now."

/** 2.2.8: agents whose approval or Ask dialog waits while herdr may call them working: the Questions view reads them too. */
internal val QUESTION_CANDIDATE_AGENTS = setOf("omp", "pi", "agy", "codex")

/** 2.2.20: a typed answer whose Enter was refused before it ran. */
internal const val CARD_TYPED_NO_ENTER = "Your text is in the answer box on the computer, but Enter was not pressed. Check the pane, then answer again."

/** 2.2.8: a card answer whose keys failed after the check passed. */
internal const val CARD_MAY_HAVE_SENT = "Could not confirm delivery: the answer may have been sent. Check the pane before answering again."

/** Shown when the card was refreshed instead of sending the answer. */
internal const val CURRENT_CARD_NOTE = "Not sent. The question on screen is different now. Choose an answer on the current card."
/** 2.2.15: an agent's update is approved on its card, never by voice (it quits and restarts the agent). */
internal const val UPDATE_VOICE_NOTE = "Not sent by voice: approve the update on its card."
/** 2.2.15: one followed update per pane at a time. */
internal const val UPDATE_RUNNING_NOTE = "An update is already running in this pane. Its card shows how it is going."
internal const val CARD_UPDATED_NOTE = "Updated to the question on screen now. Nothing was sent; check it and tap again."
internal const val OMP_ANSWERED_NOTE = "Not sent. This question is already answered."
/** The last read at a tap found no question on the screen. */
internal const val QUESTION_GONE_NOTE = "Not sent. The question is no longer on the screen; it may have been answered in the terminal."
internal const val QUESTION_UNVERIFIED_NOTE = "Not sent. The question could not be verified. Wait for the card to refresh and try again."
/** 2.2.18: a tap that reached the answer path while the app was locked. */
internal const val LOCKED_ANSWER_NOTE = "Not sent. HerdrDroid is locked; unlock it and answer again."
/** 2.2.15: refusals and notes of the Copilot "Other" and Grok write-in answers. */
internal const val FREE_TEXT_TOO_LONG = "That answer is too long for the answer field or matches its placeholder. Shorten or rephrase it and try again."
internal const val FREE_TEXT_FIELD_HOLDS_TEXT = "Not sent. The answer field already holds text: clear it in the terminal first."
internal const val FREE_TEXT_NOT_READ_BACK = "Not submitted. The typed text could not be read back in the answer field, so Enter was not pressed; check the terminal."
internal const val FREE_TEXT_NO_RECEIPT = "Sent. The question moved on, but the agent's receipt was not seen; check the terminal."
internal const val GROK_TYPE_ON_LAST = "Not sent. Choose an option for this question; Grok sends every answer when a typed answer is entered, so type yours on the last question."
internal const val FREE_TEXT_STILL_SHOWN = "Sent. Enter was pressed, but the question still shows; check the terminal before answering again."
/** An answer's Enter went, but the screen did not confirm it. */
internal const val CLAUDE_ANSWER_UNCONFIRMED = "The terminal did not confirm the answer. Check it before sending again."
internal const val CODEX_ANSWER_UNCONFIRMED = "Answer unconfirmed. Check the live question before trying again."
internal const val ANSWER_ALREADY_SENDING = "Already sending this answer."
/** 2.2.20: after the arrows, the screen did not show the chosen row focused, so Enter was not pressed. */
internal const val ROW_NOT_FOCUSED_NOTE = "Not sent. The screen did not show your choice highlighted after moving to it, so Enter was not pressed. Send it again, or use the agent's keys in the chat."
/** hd236 B: a cut approval's highlight never drew within the wait, so Enter was not pressed. */
internal const val HERMES_CUT_NO_FOCUS_NOTE = "Not sent. Hermes did not show your choice highlighted, so Enter was not pressed. Open the terminal to answer it there."

/** The question's own answer field was not read yet. */
internal const val FIELD_UNVERIFIED_NOTE = "The current answer field could not be verified. Wait for the card to refresh and try again."
/** The highlighted row was not seen yet, so the keys to the choice are not known. */
internal const val ROW_UNSEEN_NOTE = "The highlighted option was not visible. Try the current card."
/** Claude's answer field is as it was before the try, so nothing is lost by another one. */
internal const val FIELD_NOTHING_CHANGED = "Not sent. Nothing was changed; check the current card before answering."
internal const val FIELD_UNCHANGED = "Not sent. The previous answer is unchanged."
internal const val FIELD_PUT_BACK = "Not sent. The previous answer was put back unchanged."
internal const val KEYS_UNCONFIRMED_NOTE = "Keys sent. Claude's answer was not confirmed. Check the current question before trying again."

internal const val FREE_TEXT_NO_CHECK = "Not sent. This answer needs a screen check the computer can't do here. Use the agent's keys in the chat."

/** 2.2.8: an answer tapped on a card whose command the agent shows only in part. */
internal const val CLIPPED_NOTE = "Not sent. The agent shows only part of this command: wait for the full command or open Terminal."

/** 2.2.12: short feedback after tapping Read the whole question on any card. */
internal const val QUESTION_RESCAN_OK = "question re-read"
internal const val QUESTION_RESCAN_FAILED = "could not read the whole question; open the terminal"
/** 2.2.12: the pane's note when a screen read failed in a way the read itself did not handle. */
internal const val SCREEN_READ_FAILED = "the screen could not be read"

internal const val CHAT_DRAFT_STILL_WAITING = "Still waiting to send. Tap Send to try again."
internal const val CHAT_DRAFT_OCCUPANT_CHANGED = "Not sent: another agent or session is in that pane now. Send it to the new one, or keep your draft."
internal const val CHAT_DRAFT_RETRY_MS = 1_000L
internal const val CHAT_DRAFT_RETRY_MAX = 20
internal const val CHAT_DRAFT_CHANGED = "Your draft changed. Tap Send again."

/** The next (or previous) agent pane in the list, for swiping between agents. */
internal fun neighborPaneId(panes: List<Pane>, paneId: String, step: Int): String? {
    val list = panes.filter { it.agent != null }
    val i = list.indexOfFirst { it.id == paneId }
    if (i < 0 || list.isEmpty()) return null
    return list[(i + step + list.size) % list.size].id
}

/**
 * 2.2.15 (grok's 2.2.14 re-review, left as accepted then): the one rule for what holds the message box,
 * shared by Send and When idle. Only a question card the reads confirmed counts: never the "Reading
 * it..." or couldn't-read card, a history review, or a card parsed from the opening preview (prefetched
 * text, not a fresh read; the send itself reads the pane first and holds for a dialog found there).
 */
internal fun confirmedComposerPrompt(liveQuestion: Prompt?, preview: Boolean): Prompt? =
    if (preview) null else liveQuestion?.takeUnless { it.unreadQuestion || it.readingQuestion || it.historyReviewOnly }
