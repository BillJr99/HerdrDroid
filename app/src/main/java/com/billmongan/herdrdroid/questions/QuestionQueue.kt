package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.dismissCardQueue
import com.billmongan.herdrdroid.fileCardQueue
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.WriteCommand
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
    return QuestionPrompt(o.text("header"), o.text("text"), labels.map { QuestionOption(it.first, it.second) },
        multi, free, default)
}

private fun answer(o: JSONObject): QuestionAnswer = QuestionAnswer(
    o.optInt("question", -1), o.text("label").ifEmpty { null }, o.text("text").ifEmpty { null },
    o.optBoolean("skipped", false),
)

internal fun parseQuestionList(json: String): QuestionList? = runCatching {
    val o = JSONObject(json.trim())
    if (o.optInt("v") != 1) return null
    val items = o.getJSONArray("items")
    val all = (0 until items.length()).mapNotNull(items::optJSONObject)
    val parsed = all.mapNotNull { row ->
        val id = row.text("id").takeIf { QUESTION_ID.matches(it) } ?: return@mapNotNull null
        val priv = row.optBoolean("private", false)
        // A redacted row (a private question for a caller without --private) keeps only its place and status.
        val digest = row.text("digest").takeIf { QUESTION_DIGEST.matches(it) } ?: if (priv) "" else return@mapNotNull null
        val promptsJson = row.optJSONArray("questions")
        // A private item redacted for anyone but the app has no words at all; it still counts as a question.
        val prompts = promptsJson?.let { arr -> (0 until arr.length()).mapNotNull { prompt(arr.optJSONObject(it)) } }
        // A redacted private row has no questions array at all; a public one must parse in full.
        if (prompts != null && prompts.size != promptsJson!!.length()) return@mapNotNull null
        if (!priv && (prompts == null || prompts!!.isEmpty())) return@mapNotNull null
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
            // The server's status is what it shows: a question past its time is expired even before a write runs expire.
            row.text("status").ifEmpty { row.text("state") },
            prompts.orEmpty(), answers,
            row.text("decided_by").ifEmpty { null }, row.optBoolean("delivered", false), row.optBoolean("acked", false),
            priv, defaultChoices = defaults, isUserAnswer = row.optBoolean("is_user_answer", false),
            note = row.text("note").ifEmpty { null }, delivery = row.text("delivery").ifEmpty { null },
            deliveryNote = row.text("delivery_note").ifEmpty { null }, occupant = occupant,
        )
    }
    QuestionList(o.getLong("now"), parsed.distinctBy { it.id })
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

private suspend fun Herdr.questionQueue(connection: Any, vararg args: String, cards: Boolean = false): ExecResult {
    val command = (if (cards) "HERDRDROID_QUESTION_CARDS=1 " else "") + questionQueueCommand(*args)
    return commands?.immediate(command, QUESTION_SECONDS, connection) ?: ssh.execNow(command, QUESTION_SECONDS, connection)
}

/**
 * The queue's list for the app: `HERDRDROID_QUESTION_CARDS=1` is part of the `list` command only, so the server
 * marks the phone's poll and the hook can file live prompts; `--private` brings a private question's words, with a
 * redacted-list fallback for an older tool.
 */
internal suspend fun Herdr.questionQueueList(connection: Any): ExecResult {
    val full = questionQueue(connection, "list", "--json", "--private", cards = true)
    return if (full.exit == 0) full else questionQueue(connection, "list", "--json", cards = true)
}

/** The answer payload the tool reads from a file: one object per question, the same fields it accepts. */
internal fun questionAnswersJson(answers: List<QuestionAnswer>): String = JSONArray().apply {
    answers.forEach { a -> put(JSONObject().apply {
        put("question", a.question)
        if (a.skipped) put("skipped", true) else { a.label?.let { put("label", it) }; a.text?.let { put("text", it) } }
    }) }
}.toString()

/**
 * One answer, sent once. The choices go in on standard input into a private temporary file, never on the process
 * list, and the file is removed after the tool answers. The plugin on main takes `--file`, not inline choices.
 */
internal suspend fun Herdr.questionAnswer(connection: Any, item: QuestionItem, answers: List<QuestionAnswer>): ExecResult {
    val body = questionAnswersJson(answers)
    val script = "umask 077; f=$(mktemp \"${'$'}HOME/.local/state/herdrdroid-question-answer.XXXXXX\"); cat > \"${'$'}f\"; " +
        questionQueueCommand("answer", item.id, "--digest", item.digest, "--file", "\"${'$'}f\"", "--via", "app") +
        "; rc=${'$'}?; rm -f \"${'$'}f\"; exit ${'$'}rc"
    val typed = body.toByteArray()
    return withContext(WriteCommand.MARK) { commands?.input(script, typed, connection) ?: ssh.execInputNow(script, typed, QUESTION_SECONDS, connection) }
}

/** What the tool's answer said: accepted, or why not. */
internal sealed interface QuestionSaid {
    data object Accepted : QuestionSaid
    data class Refused(val reason: String) : QuestionSaid
}

internal fun questionSaid(r: ExecResult, id: String): QuestionSaid {
    if (r.out.lineSequence().any { it.startsWith("$id answered by app") }) return QuestionSaid.Accepted
    val err = (r.err + r.out).lineSequence().firstOrNull { it.contains(id) || it.contains("user-question:") }.orEmpty()
    return QuestionSaid.Refused(when {
        "is already" in err || "closed" in err -> "closed"
        "has changed" in err || "gone" in err -> "changed"
        "only over an SSH login" in err || "not from inside" in err -> "not the app"
        else -> err.ifBlank { "not accepted" }
    })
}

/** The identity a queue card carries in the one line: its text, so the same ask from chat or a dialog is one card. */
internal fun questionIdentity(paneId: String, item: QuestionItem): String =
    if (item.private) "qn|${item.id}" else "$paneId|${cardQuestionKey(item.questions.first().text)}"

/** One row the line is fed. */
data class CardQueue(val identity: String, val since: Long, val blocks: Boolean, val title: String, val private: Boolean = false)

/**
 * The queue's rows, read once a round like the approval queue and filed into the same lines. A server where the
 * plugin is not installed is asked for nothing and shows nothing.
 */
internal class QuestionRows {
    var tick by mutableStateOf(0L)
        private set

    private val rows = LinkedHashMap<String, List<QuestionRow>>()
    private val items = HashMap<String, QuestionItem>()

    internal data class QuestionRow(val serverId: String, val paneId: String, val item: QuestionItem, val identity: String)

    /** Every open or recently ended row, holds-work first, then oldest. */
    fun visible(): List<QuestionRow> = rows.values.flatten()
        .filter { it.item.state != "expired" }
        .sortedWith(compareByDescending<QuestionRow> { it.item.holdsWork }.thenBy { it.item.sortAt })

    fun item(identity: String): QuestionItem? = items[identity]

    fun byId(id: String): QuestionItem? = items.values.firstOrNull { it.id == id }

    fun clear(serverId: String) {
        rows -= serverId
        val live = rows.values.flatten().map { it.identity }.toSet()
        items.keys.retainAll(live)
        tick++
    }

    /** Reads one server's queue and files it into the line. Same round, same route as the approvals. */
    suspend fun round(vm: AppViewModel, serverId: String, label: String) {
        val client = vm.clientFor(serverId) ?: return clear(serverId)
        val connection = client.connectionIdentity ?: return
        val installed = vm.pluginChecks.state(serverId, AppPlugin.QUESTIONS) is PluginState.Installed
        if (!installed || !vm.serverLive(serverId)) return clear(serverId)
        val r = try { client.questionQueueList(connection) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        if (vm.pluginChecks.state(serverId, AppPlugin.QUESTIONS) !is PluginState.Installed) return clear(serverId)
        val list = r?.takeIf { it.exit == 0 }?.let { parseQuestionList(it.out) }
        if (list == null) { if (r?.exit == NO_QUESTION_QUEUE) clear(serverId); return }
        val mine = list.items.filter { it.pane.isNotBlank() }
        val fresh = mine.map { item ->
            val identity = questionIdentity(item.pane, item)
            items[identity] = item
            QuestionRow(serverId, item.pane, item, identity)
        }
        rows[serverId] = fresh
        // A source that stops asking withdraws its card; the line keeps the identity if another source has it.
        val live = fresh.map { it.identity }.toHashSet()
        mine.groupBy { it.pane }.forEach { (pane, items) ->
            vm.fileCardQueue(serverId, pane, items.map { item ->
                val identity = questionIdentity(pane, item)
                CardQueue(identity, item.sortAt, blocks = item.holdsWork, title = if (item.private) "" else item.questions.first().text,
                    private = item.private)
            })
            // Gone from the queue and not answered: the card leaves unless a chat or dialog holds the same words.
            val gone = rows[serverId].orEmpty().filter { it.paneId == pane && it.identity !in live }.map { it.identity }
            vm.dismissCardQueue(serverId, pane, gone)
        }
        tick++
    }

    /** Drops every row of a server whose line the caller cleared. */
    fun forget(serverId: String) = clear(serverId)
}
