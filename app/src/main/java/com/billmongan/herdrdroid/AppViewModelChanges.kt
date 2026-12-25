package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.ChangeComments
import com.billmongan.herdrdroid.herdr.ChangeList
import com.billmongan.herdrdroid.herdr.ChangedFile
import com.billmongan.herdrdroid.herdr.Changes
import com.billmongan.herdrdroid.herdr.DoneWhenBook
import com.billmongan.herdrdroid.herdr.FileDiff
import com.billmongan.herdrdroid.herdr.LineComment
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.Turn
import com.billmongan.herdrdroid.herdr.TurnGit
import com.billmongan.herdrdroid.herdr.TurnProof
import com.billmongan.herdrdroid.herdr.askChanges
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** 2.3.1: the settings file [name] with every text sealed on the phone, as unsent messages are: how to read one and how to write or drop one. */
internal fun sealedPrefs(app: Application, name: String): Pair<(String) -> String?, (String, String?) -> Unit> {
    val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    return Pair(
        { place -> prefs.getString(place, null)?.let { sealed ->
            try {
                String(DraftSeal.open(Base64.decode(sealed, Base64.NO_WRAP))).also { if (JSONTokener(it).nextValue().let { v -> v !is JSONArray && v !is JSONObject }) throw JSONException("not a list or a record") }
            } catch (e: Exception) {
                // Only a text that is proven damaged goes aside, and is kept there. After any other failure it is read again later.
                if (!com.billmongan.herdrdroid.store.Vaults.badSeal(e) && e !is JSONException && e !is IllegalArgumentException) throw e
                prefs.edit().putString("damaged|$place", sealed).remove(place).apply()
                null
            }
        } },
        { place, json ->
            runCatching {
                prefs.edit().apply {
                    if (json == null) remove(place) else putString(place, Base64.encodeToString(DraftSeal.seal(json.toByteArray()), Base64.NO_WRAP))
                }.apply()
            }.onFailure { DiagLog.log("changes", "$name could not be saved: ${it.javaClass.simpleName}") }
        },
    )
}

/** The comments on an agent's changes that are not sent yet. */
internal fun openChangeComments(app: Application) = sealedPrefs(app, "change-comments").let { (read, write) -> ChangeComments(read, aside = true, write) }

/** The criteria sent to agents, and what a second agent said of them. */
internal fun openDoneWhen(app: Application) = sealedPrefs(app, "done-when").let { (read, write) -> DoneWhenBook(read, aside = true, write) }

internal suspend fun <T> AppViewModel.changesOf(paneId: String, mode: String, more: JSONObject.() -> Unit, parse: (String) -> T): Result<T> = try {
    val p = pane(paneId) ?: throw IllegalStateException("That pane is gone.")
    val h = herdr ?: throw IllegalStateException("Not connected.")
    val reply = h.askChanges(mode, JSONObject().put("cwd", p.cwd.ifBlank { "~" }).apply(more), changesScript)
    Result.success(withContext(Dispatchers.Default) { parse(reply) })
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/** Everything changed in the folder of the agent in [paneId]. */
internal suspend fun AppViewModel.readChanges(paneId: String): Result<ChangeList> = changesOf(paneId, "list", {}, Changes::list)

/** The lines of one of them. */
internal suspend fun AppViewModel.readFileDiff(paneId: String, f: ChangedFile): Result<FileDiff> =
    changesOf(paneId, "diff", { put("id", f.id).put("part", f.part.key).putOpt("from", f.from).putOpt("repo", f.repo) }, Changes::diff)

/**
 * Sends [comments] to the agent as one message. [shown] is the pane they were shown for. Returns why nothing was sent, or null.
 */
internal fun AppViewModel.sendChangeComments(shown: Pane, place: String, comments: List<LineComment>): String? {
    sendReviewed(shown, Changes.message(comments), "Not sent. Your comments are still here.")?.let { return it }
    changeComments.remove(place, comments)
    return null
}

/**
 * Sends [text], which the user has just read, the way the message box does: it waits while the agent works or asks something.
 * Returns why nothing was sent, or null; [none] is the reason when the send path did not take it.
 */
internal fun AppViewModel.sendReviewed(shown: Pane, text: String, none: String): String? {
    val pane = pane(shown.id)?.takeIf { it.sameCardOccupant(shown) } ?: return OCCUPANT_REFUSAL
    val route = sendComposerText(pane, text, null, null, terminalView = true, holdForAgent = shownStatus(pane) == Status.NEEDS_YOU)
    return none.takeIf { route == AppViewModel.ComposerRoute.NONE }
}

/** 2.3.1: what Git said about finished turns, by server, pane and turn, and whether the chat shows it. */
internal class TurnProofs(private val prefs: android.content.SharedPreferences) {
    class Reading(val git: Result<TurnGit>, val at: Long)

    private var shown by mutableStateOf(prefs.getBoolean("on", true))
    var on: Boolean
        get() = shown
        set(v) { shown = v; prefs.edit().putBoolean("on", v).apply() }
    val read = mutableStateMapOf<String, Reading>()
}

/** Reads what Git knows about [turn]. */
internal suspend fun AppViewModel.readTurnProof(paneId: String, turn: Turn) {
    val key = turnKey(paneId, turn)
    val r = changesOf(paneId, "proof", { put("since", turn.started.takeIf { turn.last || turn.next != null } ?: 0L).put("until", if (turn.last) 0L else turn.next ?: 1L) }, TurnProof::git)
    if (turnProofs.read.size >= 100) turnProofs.read.clear()
    turnProofs.read[key] = TurnProofs.Reading(r, System.currentTimeMillis())
}

internal fun AppViewModel.turnKey(paneId: String, turn: Turn) = "${current?.id}|$paneId|${turn.end}|${turn.last}"
