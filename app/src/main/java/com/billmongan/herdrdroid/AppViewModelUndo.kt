package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.CheckpointRefused
import com.billmongan.herdrdroid.herdr.Checkpoints
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.UndoLook
import com.billmongan.herdrdroid.herdr.UndoMark
import com.billmongan.herdrdroid.herdr.UndoResult
import com.billmongan.herdrdroid.herdr.checkpoint
import com.billmongan.herdrdroid.herdr.undoLook
import com.billmongan.herdrdroid.herdr.undoResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** The open sheet. [again]: it brings back what an undo took away. One of [look], [done] and [problem] is set once the server answered. */
internal data class UndoSheet(
    val pane: Pane, val mark: UndoMark, val again: Boolean, val look: UndoLook? = null, val done: UndoResult? = null,
    val problem: String? = null, val busy: Boolean = false,
)

/** 2.3.1: a checkpoint of the agent's folder before each message, and the way back to it (assets/checkpoint.py). */
internal class UndoHere(private val vm: AppViewModel) {
    private val app get() = vm.getApplication<Application>()
    private val store by lazy { app.getSharedPreferences("undo-here", Context.MODE_PRIVATE) }
    private val program by lazy {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out).use { o -> app.assets.open("checkpoint.py").use { it.copyTo(o) } }
        out.toByteArray()
    }

    var on by mutableStateOf(store.getBoolean("on", true))
        private set
    var marks by mutableStateOf(Checkpoints.load(store.getString("marks", null)))
        private set
    var sheet by mutableStateOf<UndoSheet?>(null)
        private set

    fun change(to: Boolean) { on = to; store.edit().putBoolean("on", to).apply() }

    private fun put(change: (List<UndoMark>) -> List<UndoMark>) {
        marks = Checkpoints.keep(change(marks), System.currentTimeMillis())
        store.edit().putString("marks", Checkpoints.save(marks)).apply()
    }

    /**
     * Makes the checkpoint for [text], right before the pane is read for the send. It never throws and never takes longer
     * than [WAIT_MS]; the message goes without one then. Pass the result to [sent] once the message went. Null: none is wanted.
     */
    suspend fun before(h: Herdr, server: String?, pane: Pane, text: String): UndoMark? {
        if (!on || server == null || pane.agent.isNullOrBlank() || !pane.cwd.startsWith("/")) return null
        val none = UndoMark(server, pane.id, Checkpoints.words(text), vm.seenNow())
        val connection = h.connectionIdentity ?: return none.copy(why = "The server was not connected.")
        val began = android.os.SystemClock.elapsedRealtime()
        val mark = try {
            withTimeoutOrNull(WAIT_MS) {
                val said = h.checkpoint(program, JSONObject().put("op", "make").put("folder", pane.cwd).put("limit", LIMIT_S), 3, connection, optional = true)
                none.copy(at = said.getLong("at") * 1000, id = said.getString("id"), root = said.getString("root"))
            } ?: none.copy(why = LATE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CheckpointRefused) {
            none.copy(why = e.message)
        } catch (e: Exception) {
            none.copy(why = "The checkpoint failed: " + DiagLog.describe(e))
        }
        DiagLog.log("undo", "${pane.id}: ${if (mark.id != null) "checkpoint" else "no checkpoint"} in ${android.os.SystemClock.elapsedRealtime() - began} ms", server)
        return mark
    }

    fun sent(mark: UndoMark?) { if (mark != null) put { it + mark } }

    fun of(server: String?, pane: String): List<UndoMark> = marks.filter { it.server == server && it.pane == pane }

    fun open(pane: Pane, mark: UndoMark, again: Boolean) {
        if ((if (again) mark.undone else mark.id) == null) return
        sheet = UndoSheet(pane, mark, again)
        look()
    }

    /** An undo that is under way goes on; its message then offers to undo it. */
    fun close() { sheet = null }

    /** Who works in the folder now, so the undo waits; each has a Stop on the sheet. */
    fun working(s: UndoSheet): List<Pane> = Checkpoints.working(vm.panes, s.mark.root, s.pane.id)

    private fun ask(s: UndoSheet, op: String) =
        JSONObject().put("op", op).put("folder", s.mark.root).put("id", if (s.again) s.mark.undone else s.mark.id)

    /** The client, if the sheet's own server is the open one. */
    private fun client(s: UndoSheet): Pair<Herdr, Any> {
        val h = vm.herdr?.takeIf { !vm.locked && vm.link == Link.CONNECTED && vm.current?.id == s.mark.server }
        return (h to h?.connectionIdentity).let { (client, connection) ->
            if (client == null || connection == null) throw CheckpointRefused("The app isn't connected to this server just now.")
            client to connection
        }
    }

    /** Runs [work] for the open sheet and shows what comes of it, unless the sheet was closed or replaced meanwhile. */
    private fun step(lost: String, work: suspend (UndoSheet) -> UndoSheet) {
        val s = sheet?.takeIf { !it.busy } ?: return
        val busy = s.copy(busy = true, problem = null)
        sheet = busy
        vm.viewModelScope.launch {
            val next = try {
                work(s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CheckpointRefused) {
                s.copy(look = null, problem = e.message)
            } catch (e: Exception) {
                s.copy(look = null, problem = "$lost (${DiagLog.describe(e)})")
            }
            if (sheet === busy) sheet = next.copy(busy = false)
        }
    }

    fun look() = step("Couldn't read the folder.") { s ->
        val (h, connection) = client(s)
        s.copy(look = undoLook(h.checkpoint(program, ask(s, "look"), SECONDS, connection)), done = null, problem = null)
    }

    /** The user's tap: only what [UndoSheet.look] shows is done, and nothing while an agent works in the folder. */
    fun undo() {
        val plan = sheet?.look?.plan ?: return
        step(UNSURE) { s ->
            val (h, connection) = client(s)
            vm.paneDispatch.run(s.mark.server to s.pane.id) {
                // Asked now: the app's own list may be a few seconds old.
                val now = Checkpoints.working(runCatching { h.panes() }.getOrElse { throw CheckpointRefused("Couldn't check whether an agent is working, so nothing was undone.") }, s.mark.root, s.pane.id)
                if (now.isNotEmpty()) throw CheckpointRefused("${now.first().agentName} started to work in this folder, so nothing was undone.")
                val done = undoResult(h.checkpoint(program, ask(s, "undo").put("plan", plan), SECONDS, connection))
                val mark = s.mark.copy(undone = done.before.takeUnless { s.again })
                put { all -> all.map { if (it == s.mark) mark else it } }
                DiagLog.log("undo", "${s.pane.id}: ${done.restored} restored, ${done.removed} removed, ${done.failedCount} left", s.mark.server)
                s.copy(mark = mark, look = null, done = done)
            }
        }
    }

    companion object {
        /** The program's own limit, and the app's for the whole trip to the server and back. */
        const val LIMIT_S = 1.5
        const val WAIT_MS = 2_500L
        private const val SECONDS = 90L
        const val LATE = "The server took too long, and the message did not wait."
        const val UNSURE = "The link broke, so the undo may or may not have run. Look again to see what is left to do. The state before it is kept in the repository."
    }
}
