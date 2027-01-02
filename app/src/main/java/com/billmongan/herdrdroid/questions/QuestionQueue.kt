package com.billmongan.herdrdroid.questions

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.fileCardQueue
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.QuestionDraft
import com.billmongan.herdrdroid.ssh.WriteCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * hd-async-questions-1231 part 4: the server question queue, read exactly like the approval queue and fed into the
 * same one card line. The tool is the plugin's `user-question`; a server without it shows nothing and no error.
 *
 * A private question is shown on the phone and goes nowhere else: its words are never written to a log, a report or
 * the adviser, and its identity in the line is its id rather than its text.
 */

internal const val QUESTION_TOOL = "user-question"
internal const val NO_QUESTION_QUEUE = 127

/** One option of a question. */
internal data class QuestionOption(val label: String, val description: String)

/** One question of a set: its words, its options, and what a choice may be. */
internal data class QuestionPrompt(
    val header: String,
    val text: String,
    val options: List<QuestionOption>,
    val multi: Boolean,
    val freeText: Boolean,
    val default: String?,
    /** The asking agent's own advice: one label, or a list when [multi]. Advice only, never an answer. */
    val recommended: List<String> = emptyList(),
    val recommendedReason: String? = null,
)

/** One recorded answer: an option label, typed text, or an explicit skip. */
internal data class QuestionAnswer(val question: Int, val label: String?, val text: String?, val skipped: Boolean = false)

/** A default the agent named for itself, shown as a choice that was never made. */
internal data class QuestionChoice(val question: Int, val label: String)

/** One question the server holds. [private] ones are shown on the phone only. */
internal data class QuestionItem(
    val id: String,
    val digest: String,
    val pane: String,
    val tab: String,
    val agent: String,
    val card: String,
    val holdsWork: Boolean,
    val created: Long,
    val expires: Long,
    val state: String,
    val questions: List<QuestionPrompt>,
    val answers: List<QuestionAnswer>,
    val decidedBy: String?,
    val delivered: Boolean,
    val acked: Boolean,
    val private: Boolean,
    /** The choices the agent said it would take with no answer; only a defaulted card has them. */
    val defaultChoices: List<QuestionChoice> = emptyList(),
    /** True when the recorded answer is the user's own, not a default. */
    val isUserAnswer: Boolean = false,
    val note: String? = null,
    val delivery: String? = null,
    val deliveryNote: String? = null,
    val occupant: List<String> = emptyList(),
) {
    /** What a card sorts by: an item that holds an agent up comes first, then the oldest. */
    val sortAt: Long get() = created

    /** No answer from the user: the agent went on with its own default. Never looks answered. */
    val defaulted: Boolean get() = state == "defaulted"

    /** The choices to tell the server about, in question order. */
    fun answersJson(): String {
        val rows = JSONArray()
        for (a in answers) rows.put(JSONObject().apply {
            put("question", a.question)
            if (a.skipped) put("skipped", true) else {
                a.label?.let { put("label", it) }
                a.text?.let { put("text", it) }
            }
        })
        return rows.toString()
    }

    /** For a log or a report: a private question keeps only that it exists. */
    fun redacted(): QuestionItem = if (!private) this else copy(
        pane = "", tab = "", agent = "", card = "", questions = questions.map {
            QuestionPrompt("[private]", "", emptyList(), multi = false, freeText = false, default = null)
        }, answers = emptyList(), decidedBy = null, defaultChoices = emptyList(), isUserAnswer = false,
        note = null, delivery = null, deliveryNote = null, occupant = emptyList(),
    )
}

/** A read of the queue: its questions and the server's clock (seconds). */
internal data class QuestionList(val now: Long, val items: List<QuestionItem>)

private val QUESTION_ID = Regex("""QN-[0-9a-f]{8}""")
private val QUESTION_DIGEST = Regex("""[0-9a-f]{64}""")

private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

private fun prompt(o: JSONObject): QuestionPrompt? {
    val options = o.optJSONArray("options") ?: return null
    val labels = (0 until options.length()).mapNotNull { options.optJSONObject(it)?.let { opt ->
        opt.text("label").takeIf { it.isNotBlank() }?.let { it to opt.text("description") } } }
    if (labels.isEmpty() || labels.size != options.length()) return null
    val multi = o.optBoolean("multi", false)
    val free = o.optBoolean("free_text", false)
    val default = o.text("default").takeIf { it.isNotEmpty() }
    if (default != null && labels.none { it.first == default }) return null
    val recommended = when (val value = o.opt("recommended")) {
        null, org.json.JSONObject.NULL -> emptyList<String>()
        is String -> listOf(value)
        is org.json.JSONArray -> List(value.length()) { value.opt(it) as? String ?: return null }
        else -> return null
    }.filter { label -> labels.any { it.first == label } }.distinct()
    val reason = o.optString("recommended_reason").ifEmpty { null }
    return QuestionPrompt(o.text("header"), o.text("text"), labels.map { QuestionOption(it.first, it.second) },
        multi, free, default, recommended, reason)
}

private fun answer(o: JSONObject): QuestionAnswer = QuestionAnswer(
    o.optInt("question", -1), o.text("label").ifEmpty { null }, o.text("text").ifEmpty { null },
    o.optBoolean("skipped", false),
)

internal fun parseQuestionList(json: String): QuestionList? = runCatching {
    val o = JSONObject(json.trim())
    if (o.optInt("v") != 1) return null
    val now = o.getLong("now")
    val items = o.getJSONArray("items")
    val all = (0 until items.length()).mapNotNull(items::optJSONObject)
    if (all.size != items.length()) return null
    val parsed = all.mapNotNull { row ->
        val id = row.text("id").takeIf { QUESTION_ID.matches(it) } ?: return null
        val priv = row.optBoolean("private", false)
        if (priv && !row.has("digest") && !row.has("questions")) return@mapNotNull null
        val digest = row.text("digest").takeIf { QUESTION_DIGEST.matches(it) } ?: return null
        if (row.text("state").isBlank() || row.text("pane").isBlank() || !row.has("expires")) return null
        val promptsJson = row.optJSONArray("questions")
        val prompts = promptsJson?.let { arr -> (0 until arr.length()).mapNotNull { prompt(arr.optJSONObject(it)) } }
        if (prompts == null || prompts.isEmpty() || prompts.size != promptsJson.length()) return null
        val answersJson = row.optJSONArray("answers")
        val answers = answersJson?.let { arr -> (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i) }.map(::answer) }.orEmpty()
        val defaultsJson = row.optJSONArray("default_choices")
        val defaults = defaultsJson?.let { arr -> (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i) }
            ?.mapNotNull { o -> o.text("label").takeIf { it.isNotBlank() }?.let { QuestionChoice(o.optInt("question", -1), it) } } }.orEmpty()
        val occupantJson = row.optJSONArray("occupant")
        val occupant = occupantJson?.let { arr -> (0 until arr.length()).mapNotNull { i -> if (arr.isNull(i)) null else arr.optString(i) } }.orEmpty()
        QuestionItem(
            id, digest, row.text("pane"), row.text("tab"), row.text("agent"), row.text("card"),
            row.optBoolean("holds_work", false), row.optLong("created"), row.optLong("expires"),
            when {
                row.text("state") != "open" -> row.text("state")
                row.text("status").isNotEmpty() && row.text("status") != "open" -> row.text("status")
                now >= row.optLong("expires") -> "expired"
                else -> "open"
            },
            prompts, answers,
            row.text("decided_by").ifEmpty { null }, row.optBoolean("delivered", false), row.optBoolean("acked", false),
            priv, defaultChoices = defaults, isUserAnswer = row.optBoolean("is_user_answer", false),
            note = row.text("note").ifEmpty { null }, delivery = row.text("delivery").ifEmpty { null },
            deliveryNote = row.text("delivery_note").ifEmpty { null }, occupant = occupant,
        )
    }
    QuestionList(now, parsed.distinctBy { it.id })
}.getOrNull()

/** The tool's folder search, the same shape as the approval queue's, so a link or a copy both work. */
internal fun questionToolFinder(): String =
    TOOL_FOLDERS.joinToString(" ") { "$it/$QUESTION_TOOL" } +
        """ "${'$'}HOME"/.local/bin/*-$QUESTION_TOOL "${'$'}HOME"/bin/*-$QUESTION_TOOL"""

internal fun questionQueueScript(run: String, vararg args: String): String =
    "sh -c " + shq("""for q in ${questionToolFinder()}; do if [ -x "${'$'}q" ]; then $run; fi; done; exit $NO_QUESTION_QUEUE""") +
        " question-queue " + args.joinToString(" ", transform = ::shq)

private val TOOL_FOLDERS = listOf("\"${'$'}HOME\"/.local/bin", "\"${'$'}HOME\"/bin", "/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin")

internal fun questionQueueCommand(vararg args: String): String = questionQueueScript("""exec "${'$'}q" "${'$'}@"""", *args)

private const val QUESTION_SECONDS = 15L
private const val RETRY_CAPABILITY_MS = 60_000L

private suspend fun Herdr.questionQueue(connection: Any, vararg args: String): ExecResult {
    val command = (if (args.first() == "list") "HERDRDROID_QUESTION_CARDS=1 " else "") + questionQueueCommand(*args)
    return commands?.immediate(command, QUESTION_SECONDS, connection) ?: ssh.execNow(command, QUESTION_SECONDS, connection)
}

private suspend fun Herdr.acceptsStdin(connection: Any): Boolean {
    val info = questionQueue(connection, "info")
    if (info.exit == 2) return false
    check(info.exit == 0)
    val o = JSONObject(info.out)
    check(o.optInt("v") == 1 && o.optString("plugin_id") == "herdrdroid.questions" && o.opt("ok") == true)
    return o.opt("answer_stdin") == true
}

/** Only the request id and digest travel in arguments. Keep the private reply on standard input. */
internal suspend fun Herdr.questionAnswer(connection: Any, item: QuestionItem, answers: List<QuestionAnswer>): ExecResult {
    val command = questionQueueCommand("answer", item.id, "--digest", item.digest, "--stdin", "--via", "app")
    val input = """{"answers":${item.copy(answers = answers).answersJson()}}""".toByteArray()
    return try {
        withContext(WriteCommand.MARK) {
            commands?.input(command, input, connection) ?: ssh.execInputNow(command, input, QUESTION_SECONDS, connection)
        }
    } finally {
        input.fill(0)
    }
}

/** What the tool's answer said: accepted, or why not. */
internal sealed interface QuestionSaid {
    data object Accepted : QuestionSaid
    data class Refused(val reason: String) : QuestionSaid
}

internal fun questionSaid(r: ExecResult, id: String): QuestionSaid {
    if (r.exit == 0 && r.out.lineSequence().any { it.startsWith("$id answered by app") }) return QuestionSaid.Accepted
    val err = (r.err + r.out).lineSequence().firstOrNull { it.contains(id) || it.contains("user-question:") }.orEmpty()
    return QuestionSaid.Refused(when {
        "is already" in err || "closed" in err -> "closed"
        "has changed" in err || "gone" in err -> "changed"
        "only over an SSH login" in err || "not from inside" in err -> "not the app"
        else -> "not accepted"
    })
}

/** The text and pane can stay the same while the request or its choices change. */
internal fun questionIdentity(serverId: String, item: QuestionItem) = "qn|$serverId|${item.id}|${item.digest}"

data class CardQueue(val identity: String, val since: Long, val blocks: Boolean, val title: String, val private: Boolean = false)

internal class QuestionRows {
    internal data class QuestionRow(val serverId: String, val paneId: String, val item: QuestionItem,
        val identity: String, val canAnswer: Boolean, val serverLabel: String)

    // The screen can leave composition while the queue continues to receive questions.
    val drafts = mutableStateMapOf<String, QuestionDraft>()
    private val rows = mutableStateMapOf<String, List<QuestionRow>>()
    private val reads = mutableMapOf<String, Any>()
    private val sending = mutableStateMapOf<String, Boolean>()
    private class Session(val connection: Any) {
        var privateRetryAt = 0L
        var stdinRetryAt = 0L
        var stdinSupported = false

        suspend fun acceptsAnswers(client: Herdr): Boolean {
            if (!stdinSupported && SystemClock.elapsedRealtime() >= stdinRetryAt) {
                stdinSupported = client.acceptsStdin(connection)
                if (!stdinSupported) stdinRetryAt = SystemClock.elapsedRealtime() + RETRY_CAPABILITY_MS
            }
            return stdinSupported
        }
    }
    private val sessions = mutableMapOf<String, Session>()
    private val lastGood = mutableMapOf<String, Long>()
    private val failures = mutableStateMapOf<String, Int>()
    private val restoring = mutableMapOf<String, QuestionDraft>()
    val unconfirmed = mutableStateMapOf<String, Boolean>()

    fun stale(server: String) = server in failures
    fun warning(server: String): String? {
        val misses = failures[server] ?: return null
        val time = lastGood[server] ?: return null
        if (misses < 2) return "Waiting for an update before you can answer."
        val stamp = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(time))
        return "Not updated since $stamp. Wait for a fresh list before answering."
    }

    fun saveDrafts(): HashMap<String, QuestionDraft> {
        val saved = HashMap<String, QuestionDraft>()
        for (row in visible()) if (!row.item.private && !row.item.defaulted) {
            drafts[row.identity]?.let { saved[row.identity] = it }
        }
        return saved
    }

    fun restoreDrafts(saved: Map<String, QuestionDraft>) {
        restoring.putAll(saved)
        for (server in lastGood.keys) applyRestored(server, rows[server].orEmpty())
    }

    // Process recreation may restore the screen before the first poll. Never attach a draft to a different request.
    private fun applyRestored(server: String, fresh: List<QuestionRow>) {
        if (restoring.isEmpty()) return
        for (row in fresh) if (!row.item.private && !row.item.defaulted && row.identity !in drafts) {
            restoring[row.identity]?.let { drafts[row.identity] = it }
        }
        restoring.keys.removeAll { it.startsWith("qn|$server|") }
    }

    private var current by mutableStateOf<String?>(null)

    fun visible() = rows.values.flatten().sortedWith(compareByDescending<QuestionRow> { it.item.holdsWork }
        .thenBy { it.item.sortAt }.thenBy { it.identity })

    fun shown(all: List<QuestionRow>) = all.firstOrNull { it.identity == current } ?: all.firstOrNull()

    fun later(row: QuestionRow) {
        val all = visible()
        if (shown(all) != row) return
        current = all[(all.indexOf(row) + 1) % all.size].identity
    }

    fun busy(row: QuestionRow) = row.identity in sending

    fun start(server: String, item: QuestionItem): Boolean {
        val key = questionIdentity(server, item)
        val open = shown(visible()) ?: return false
        if (stale(server) || key != open.identity || !open.canAnswer || open.item.defaulted || key in sending) return false
        unconfirmed.remove(key)
        sending[key] = true
        return true
    }

    fun finish(server: String, item: QuestionItem) { sending.remove(questionIdentity(server, item)) }

    private fun replace(vm: AppViewModel, server: String, fresh: List<QuestionRow>) {
        val before = rows[server].orEmpty()
        val pinned = shown(visible())?.identity
        if (fresh.isEmpty()) rows.remove(server) else rows[server] = fresh
        val live = fresh.filter { !it.item.defaulted }.map { it.identity }.toSet()
        before.filter { it.identity !in live }.forEach {
            drafts.remove(it.identity)
            unconfirmed.remove(it.identity)
        }
        applyRestored(server, fresh)
        val groups = fresh.groupBy { it.paneId }
        // An empty group removes the last queue card from a pane without touching chat or approvals.
        for (pane in before.map { it.paneId }.toSet() + groups.keys) {
            vm.fileCardQueue(server, pane, groups[pane].orEmpty().map { row ->
                val safe = row.item.redacted()
                CardQueue(row.identity, safe.sortAt, safe.holdsWork, safe.questions.first().text, safe.private)
            })
        }
        val all = visible()
        current = pinned?.takeIf { key -> all.any { it.identity == key } } ?: all.firstOrNull()?.identity
    }

    fun clear(vm: AppViewModel, server: String) {
        reads.remove(server)
        sessions.remove(server)
        lastGood.remove(server)
        failures.remove(server)
        replace(vm, server, emptyList())
    }

    fun retain(vm: AppViewModel, servers: Set<String>) {
        if (servers.isEmpty()) restoring.clear()
        (rows.keys + reads.keys + sessions.keys + failures.keys).filterNot { it in servers }.forEach { clear(vm, it) }
    }

    fun accepted(vm: AppViewModel, server: String, item: QuestionItem) {
        reads.remove(server)
        replace(vm, server, rows[server].orEmpty().filterNot { it.identity == questionIdentity(server, item) })
    }

    fun poll(vm: AppViewModel, server: String, label: String) {
        if (server in reads) return
        vm.viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { round(vm, server, label) }
    }

    suspend fun round(vm: AppViewModel, serverId: String, label: String) {
        fun plugin() = vm.pluginChecks.state(serverId, AppPlugin.QUESTIONS)
        fun gone() = vm.locked || !vm.serverLive(serverId) || plugin() is PluginState.Absent ||
            (plugin() as? PluginState.Installed)?.enabled == false
        fun failed() {
            if (serverId in rows) failures[serverId] = (failures[serverId] ?: 0) + 1
        }
        if (gone()) return clear(vm, serverId)
        if (plugin() !is PluginState.Installed) return failed()
        val client = vm.clientFor(serverId) ?: return clear(vm, serverId)
        val connection = client.connectionIdentity ?: return clear(vm, serverId)
        val session = sessions[serverId]?.takeIf { it.connection === connection }
            ?: Session(connection).also { sessions[serverId] = it }
        val read = Any()
        reads[serverId] = read
        try {
            val withPrivate = SystemClock.elapsedRealtime() >= session.privateRetryAt
            val result = if (withPrivate) client.questionQueue(connection, "list", "--json", "--private")
                else client.questionQueue(connection, "list", "--json")
            if (reads[serverId] !== read) return
            if (gone()) return clear(vm, serverId)
            if (vm.clientFor(serverId)?.connectionIdentity !== connection) return failed()
            if (result.exit == NO_QUESTION_QUEUE) return clear(vm, serverId)
            if (withPrivate && (result.exit == 2 || result.exit == 5)) {
                session.privateRetryAt = SystemClock.elapsedRealtime() + RETRY_CAPABILITY_MS
            }
            if (result.exit != 0) return failed()
            val list = parseQuestionList(result.out) ?: return failed()
            val live = list.items.filter { it.state == "open" || it.defaulted }
            val supported = live.any { !it.defaulted } && session.acceptsAnswers(client)
            if (reads[serverId] !== read) return
            if (gone()) return clear(vm, serverId)
            if (vm.clientFor(serverId)?.connectionIdentity !== connection || plugin() !is PluginState.Installed) return failed()
            failures.remove(serverId)
            lastGood[serverId] = System.currentTimeMillis()
            replace(vm, serverId, live.map { QuestionRow(serverId, it.pane, it, questionIdentity(serverId, it), supported, label) })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (reads[serverId] === read) failed()
        } finally {
            if (reads[serverId] === read) reads.remove(serverId)
        }
    }
}
