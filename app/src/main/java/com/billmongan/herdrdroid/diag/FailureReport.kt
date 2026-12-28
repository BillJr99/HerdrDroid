package com.billmongan.herdrdroid.diag

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.INSTALLED_AGENT_NAMES
import com.billmongan.herdrdroid.herdr.sha256Hex
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

/** One failure, with everything already masked ([maskScreen]) except [reason], which only names it. */
internal data class Failure(
    val serverId: String, val paneId: String?, val agent: String?, val reason: String,
    /** The report's text above the screen. */
    val lines: List<String>,
    val screen: List<String>?,
    /** Why [screen] stays out of the report until the user adds it, or null when it is in it. */
    val leftOut: String?,
    /** Tells one question from another that failed for the same reason. */
    val mark: String? = null,
    val at: Long,
)

/** The line above a report's screen rows. It stays in, so the rows are always known for what they are. */
internal const val SCREEN_MARK = "Screen at that moment:"

/**
 * 2.2.33: a failure as it was when it happened. It waits on the phone as a moment until the user reviews it; once saved
 * or shared it is [kept], in the Reports list. [lines] is all of its text but the first two lines and [note].
 */
internal data class FailureReport(
    val id: String, val key: String, val base: String, val serverId: String, val paneId: String?, val agent: String,
    val title: String, val at: Long, val lastAt: Long, val count: Int, val lines: List<String>,
    val leftOut: String? = null, val note: String = "", val kept: Boolean = false,
    /** Where it was saved on its server. */
    val path: String? = null,
    /** 2.3.2: whether its pane was known not to be private then, so its screen may go into a public issue; null before 2.3.2. */
    val open: Boolean? = null,
    /** 2.3.2: the public issue's address, "" when a post may or may not have gone, null when none was tried. */
    val issue: String? = null,
) {
    val fileName: String get() = "report-$agent-${stamp("yyyyMMdd-HHmm", at)}.txt"

    fun text(lines: List<String> = this.lines, note: String = this.note): String =
        (listOf("HerdrDroid problem report", times()) + lines + listOfNotNull(note.trim().takeIf { it.isNotEmpty() }?.let { "\nNote: $it" }))
            .joinToString("\n") + "\n"

    fun times(): String = "Happened " + (if (count == 1) "once" else "$count times") + ", " + when {
        count == 1 -> "at ${stamp(DAY, at)} UTC"
        at == lastAt -> "last at ${stamp(DAY, lastAt)} UTC"
        else -> "last at ${stamp(DAY, lastAt)} UTC; this is from ${stamp(DAY, at)} UTC"
    }

    private companion object {
        const val DAY = "yyyy-MM-dd HH:mm"
        fun stamp(pattern: String, at: Long): String =
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(at))
    }
}

/**
 * The failures and reports on this phone, one small file each in [dir], written on [disk]. A screen that was left out is
 * in memory only. The files are read on [disk] too: until [ready], the reports from before the app started are missing.
 */
internal class FailureReports(private val dir: File, private val disk: Executor = Executor { it.run() }) {
    private val all = LinkedHashMap<String, FailureReport>()
    private val screens = HashMap<String, List<String>>()
    /** The ids of early reports that joined a stored one, with its id ([join]). */
    private val joined = HashMap<String, String>()
    /** The reports whose last write failed; touched on [disk] only. */
    private val unwritten = mutableSetOf<String>()
    /** The waiting messages whose failure was noted, so a row that stays on screen counts once ([com.billmongan.herdrdroid.watchRowFailures]). */
    val rowsSeen = mutableSetOf<String>()
    /** The report being reviewed: its text stays as it is. */
    var reviewing: String? = null
    var version by mutableStateOf(0)
        private set

    /** Whether the reports kept earlier are in. */
    var ready by mutableStateOf(false)
        private set

    init { disk.execute(::load) }

    private fun load() {
        val old = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
            runCatching { read(JSONObject(f.readText())) }.getOrElse { f.delete(); null }
        }.sortedBy { it.lastAt }
        synchronized(this) {
            // What was noted while they were read is newer, so it comes after them.
            val since = all.values.toList()
            all.clear()
            (old + since).forEach { all[it.id] = it }
            since.forEach(::join)
            ready = true
            version++
        }
    }

    /**
     * Joins [early], noted before the stored reports were in, to the stored report of the same failure. That one keeps its
     * id, and its text once the user kept it. Beside a kept one, an early one that the user kept or is reviewing stays.
     */
    private fun join(early: FailureReport) {
        val stored = all.values.filter { it.key == early.key && it.id != early.id }.maxWithOrNull(compareBy({ it.kept }, { it.lastAt })) ?: return
        if (stored.kept && (early.kept || early.id == reviewing)) return
        val screen = screens[early.id]
        delete(early.id)
        joined[early.id] = stored.id
        if (!stored.kept && !early.kept && screen != null) screens[stored.id] = screen
        put((if (stored.kept) stored else early).copy(id = stored.id, count = stored.count + early.count, lastAt = early.lastAt))
    }

    private fun now(id: String): String = joined[id] ?: id

    /** Notes [f]. The same failure of the same pane again is counted; a report that is kept or under review keeps its text. */
    @Synchronized fun record(f: Failure): FailureReport {
        val base = base(f.serverId, f.paneId, f.agent, f.reason)
        val key = sha256Hex("$base|${f.mark.orEmpty()}".toByteArray())
        val old = all.values.filter { it.key == key }.maxByOrNull { it.lastAt }
        // One failure can be said in two places at once.
        if (old != null && f.at - old.lastAt in 0 until SAME_MS) return old
        if (old != null && (old.kept || old.id == reviewing?.let(::now))) return put(old.copy(count = old.count + 1, lastAt = f.at))
        val id = old?.id ?: sha256Hex("$key|${f.at}".toByteArray()).take(16)
        if (f.leftOut != null && f.screen != null) screens[id] = f.screen else screens.remove(id)
        return put(FailureReport(id, key, base, f.serverId, f.paneId, INSTALLED_AGENT_NAMES.firstOrNull { it == f.agent } ?: "agent",
            f.lines.firstOrNull().orEmpty(), f.at, f.at, (old?.count ?: 0) + 1,
            f.lines + if (f.leftOut == null) screenLines(f.screen) else emptyList(), f.leftOut, open = f.leftOut == null,
            issue = old?.issue))
    }

    /** The newest report of [reason] in [paneId]. */
    @Synchronized fun find(serverId: String, paneId: String?, agent: String?, reason: String, mark: String? = null): FailureReport? {
        val base = base(serverId, paneId, agent, reason)
        val key = mark?.let { sha256Hex("$base|$it".toByteArray()) }
        return all.values.filter { it.base == base && (key == null || it.key == key) }
            .maxByOrNull { it.lastAt }
    }

    @Synchronized fun get(id: String): FailureReport? = all[now(id)]

    /** The Reports list, newest first. */
    @Synchronized fun kept(): List<FailureReport> = all.values.filter { it.kept }.sortedByDescending { it.lastAt }

    /** The screen that was left out, or null once the app was locked or closed. */
    @Synchronized fun leftOutScreen(id: String): List<String>? = screens[now(id)]?.let(::screenLines)

    /** Keeps [id] with the text the user left in it. */
    @Synchronized fun keep(id: String, lines: List<String>, note: String): FailureReport? {
        val r = get(id) ?: return null
        screens.remove(r.id)
        return put(r.copy(lines = lines, note = note.trim(), kept = true, leftOut = null))
    }

    /** Whether [id] is in this phone's storage as it is now, once every write asked for so far is done. */
    suspend fun stored(id: String): Boolean = suspendCancellableCoroutine { c -> disk.execute { c.resume(synchronized(this) { now(id) } !in unwritten) } }

    @Synchronized fun saved(id: String, path: String) { get(id)?.let { put(it.copy(path = path)) } }

    @Synchronized fun issue(id: String, url: String?) { get(id)?.let { put(it.copy(issue = url)) } }

    @Synchronized fun delete(report: String) {
        val id = now(report)
        all.remove(id)
        screens.remove(id)
        disk.execute { File(dir, "$id.json").delete(); unwritten.remove(id) }
        version++
    }

    /** The app was locked: screens that were never written down go. */
    @Synchronized fun forgetScreens() { screens.clear(); version++ }

    private fun put(r: FailureReport): FailureReport {
        all.remove(r.id)
        all[r.id] = r
        // Written beside and renamed, so a report is whole or absent.
        disk.execute {
            val written = runCatching {
                dir.mkdirs()
                val part = File(dir, "${r.id}.part")
                part.writeText(write(r).toString())
                part.renameTo(File(dir, "${r.id}.json"))
            }.getOrDefault(false)
            if (written) unwritten.remove(r.id) else unwritten.add(r.id)
        }
        val (kept, moments) = all.values.filter { it.id != reviewing?.let(::now) }.partition { it.kept }
        (kept.dropLast(KEEP) + moments.dropLast(MOMENTS)).forEach { delete(it.id) }
        version++
        return r
    }

    companion object {
        /** Reports kept in the list, and failures nobody has reported. */
        const val KEEP = 50
        const val MOMENTS = 20
        /** The rows of a screen that a report holds. */
        const val MAX_ROWS = 200
        private const val SAME_MS = 2_000L

        private val FAILED = Regex(
            """\bnot (?:yet )?(?:sent|confirmed|answered|submitted|cleared|run)\b|\b(?:unconfirmed|unsent)\b|nothing was (?:sent|typed)|""" +
                """(?:couldn['’]t|could not|can['’]t|cannot) (?:be )?(?:send|sent|confirm|verif|check)|may have (?:already )?(?:gone|run|reached|been sent)|""" +
                """was not (?:sent|pressed|typed)|(?:was|is) refused|refused the answer""", RegexOption.IGNORE_CASE)

        /** Whether [text] says that a message or an answer was not sent, or that it is not known. */
        fun isFailure(text: String?): Boolean = text != null && FAILED.containsMatchIn(text)

        private fun base(serverId: String, paneId: String?, agent: String?, reason: String): String =
            sha256Hex("$serverId|${paneId.orEmpty()}|${agent.orEmpty()}|${reason.trim().lowercase().replace(Regex("\\d+"), "#")}".toByteArray())

        fun screenLines(rows: List<String>?): List<String> =
            if (rows == null) listOf("Screen: the app was not reading this pane then.")
            else listOf(SCREEN_MARK) + rows

        private fun write(r: FailureReport) = JSONObject().put("id", r.id).put("key", r.key).put("base", r.base).put("server", r.serverId)
            .put("pane", r.paneId).put("agent", r.agent).put("title", r.title).put("at", r.at).put("last", r.lastAt).put("count", r.count)
            .put("lines", JSONArray(r.lines)).put("leftOut", r.leftOut).put("note", r.note).put("kept", r.kept).put("path", r.path)
            .put("open", r.open).put("issue", r.issue)

        private fun read(o: JSONObject): FailureReport {
            fun text(name: String) = if (o.isNull(name)) null else o.getString(name)
            val lines = o.getJSONArray("lines")
            return FailureReport(o.getString("id"), o.getString("key"), o.getString("base"), o.getString("server"), text("pane"),
                o.getString("agent"), o.getString("title"), o.getLong("at"), o.getLong("last"), o.getInt("count"),
                List(lines.length()) { lines.getString(it) }, text("leftOut"), o.getString("note"), o.getBoolean("kept"), text("path"),
                if (o.isNull("open")) null else o.getBoolean("open"), text("issue"))
        }
    }
}
