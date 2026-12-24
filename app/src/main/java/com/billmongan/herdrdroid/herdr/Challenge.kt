package com.billmongan.herdrdroid.herdr

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.3.1: "Done when..." and "Challenge this". The user writes criteria into a message, the app keeps what was sent and when,
 * and a second agent checks the work against them. What the second agent did not say clearly is never shown as met.
 */

/** The "Done when:" part of a message. */
object DoneWhenText {
    private val HEAD = Regex("""^\s*done when\s*(?::|\.\.\.|…)\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("""^\s*(?:\d{1,2}[.)]|[-*•])\s+""")

    private class Part(val from: Int, val until: Int, val criteria: List<String>)

    /** The last such part: its heading and the lines under it, up to an empty line or a marker line of the app. */
    private fun part(lines: List<String>): Part? {
        val from = lines.indexOfLast { HEAD.matches(it) }
        if (from < 0) return null
        val under = lines.drop(from + 1).takeWhile { it.isNotBlank() && !it.startsWith("----") }
        val inline = HEAD.matchEntire(lines[from])!!.groupValues[1]
        return Part(from, from + 1 + under.size, clean(listOf(inline) + under))
    }

    fun clean(lines: List<String>): List<String> = lines.map { it.replace(BULLET, "").trim() }.filter { it.isNotEmpty() }.distinct()

    fun of(message: String): List<String> = part(message.lines())?.criteria.orEmpty()

    /** [message] with [criteria] in place of the ones it has; with none, only without them. */
    fun put(message: String, criteria: List<String>): String {
        val rest = without(message)
        val own = clean(criteria)
        if (own.isEmpty()) return rest
        return (if (rest.isBlank()) "" else rest.trimEnd() + "\n\n") + "Done when:\n" + own.mapIndexed { i, c -> "${i + 1}. $c" }.joinToString("\n")
    }

    fun without(message: String): String {
        val lines = message.lines()
        val p = part(lines) ?: return message
        return (lines.take(p.from) + lines.drop(p.until)).joinToString("\n").trimEnd()
    }
}

/**
 * One criterion. [at]: when it was sent, or for a [late] one when it was written: after the work began, and not sent to the
 * agent that does the work. [gone]: when it was taken out; it stays in the list.
 */
data class Criterion(val text: String, val at: Long, val late: Boolean = false, val gone: Long? = null)

/** The check asked of the agent in [pane]. [criteria]: what it was asked. [answer]: its reply as read, or null. */
data class Challenge(
    val id: String, val pane: String, val agent: String?, val name: String, val terminal: String?, val at: Long,
    val criteria: List<Criterion>, val answer: String? = null,
)

/**
 * The criteria of one message, with the agent and session it went to. [about]: the message's first line, null when no message
 * had criteria. [during]: the agent was already working when it arrived.
 */
data class DoneWhen(
    val id: String, val at: Long, val about: String?, val agent: String?, val session: String?, val terminal: String?,
    val criteria: List<Criterion>, val during: Boolean = false, val challenge: Challenge? = null,
) {
    val live: List<Criterion> get() = criteria.filter { it.gone == null }

    /** Whether [p] still holds the agent and session this went to. */
    fun isFor(p: Pane): Boolean = agent == p.agent &&
        if (session != null && p.namedSession != null) session == p.namedSession else terminal == p.terminalId

    /** The criteria as the user left them at [now]. What was sent keeps its time; the rest is marked. */
    fun edited(texts: List<String>, now: Long): DoneWhen {
        val want = DoneWhenText.clean(texts)
        val kept = criteria.mapNotNull { c ->
            when {
                c.text in want -> c.copy(gone = null)
                c.late -> null
                else -> c.copy(gone = c.gone ?: now)
            }
        }
        return copy(criteria = kept + want.filter { w -> kept.none { it.text == w } }.map { Criterion(it, now, late = true) })
    }

    companion object {
        /** Null when [text] has no criteria. */
        fun sent(text: String, pane: Pane, at: Long, during: Boolean): DoneWhen? {
            val criteria = DoneWhenText.of(text).ifEmpty { return null }
            val about = DoneWhenText.without(text).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(ABOUT_MAX).orEmpty()
            return DoneWhen(Challenges.newId(), at, about, pane.agent, pane.namedSession, pane.terminalId, criteria.map { Criterion(it, at) }, during)
        }

        /** Criteria written on the phone when no message had any. */
        fun late(texts: List<String>, pane: Pane, now: Long): DoneWhen =
            DoneWhen(Challenges.newId(), now, null, pane.agent, pane.namedSession, pane.terminalId, emptyList()).edited(texts, now)

        private const val ABOUT_MAX = 80
    }
}

/** What Git says about the folder; null where it is not known. */
data class WorkFacts(val folder: String, val commits: List<String>?, val moreCommits: Boolean, val files: List<String>?, val moreFiles: Boolean)

enum class ChallengeVerdict(val label: String) {
    MET("Met"), NOT_MET("Not met"), CANT_TELL("Can't tell"),
    /** It wrote something else, or two things. */
    UNCLEAR("No clear answer"),
    NONE("No answer"),
}

data class Finding(val criterion: Criterion, val verdict: ChallengeVerdict, val evidence: String)

object Challenges {
    fun newId(): String = SubagentTemplates.token("")

    private const val FILES_SHOWN = 20
    private const val ANSWER_MAX = 20_000
    private const val EVIDENCE_MAX = 1500

    /** What is checked when "Done when..." was skipped: the message itself, quoted at the end. */
    const val MESSAGE_CRITERION = "The work does everything that the message quoted at the end asks for."
    private const val MESSAGE_MAX = 4000

    /**
     * The whole message to the checking agent. It says nothing of what the first agent reported. [asked]: the message the work
     * is for, quoted line by line, so that no "Done when" in it counts as one for the checking agent.
     */
    fun message(id: String, criteria: List<Criterion>, work: WorkFacts, asked: String? = null): String {
        val commits = when {
            work.commits == null -> "not known"
            work.commits.isEmpty() -> if (work.moreCommits) "not known" else "none"
            else -> work.commits.joinToString(", ") + if (work.moreCommits) " and maybe more" else ""
        }
        val files = work.files?.let { f ->
            if (f.isEmpty()) "none" else f.take(FILES_SHOWN).joinToString(", ") +
                if (work.moreFiles || f.size > FILES_SHOWN) " and more (see git status)" else ""
        } ?: "not known"
        val list = criteria.mapIndexed { i, c -> "${i + 1}. ${c.text}" + if (c.late) " (written after the work began)" else "" }
        val form = criteria.indices.joinToString("\n") { "${it + 1}. <met, not met or can't tell>: <evidence>" }
        return redactSecrets(
            """
            |Please check work that another agent did, against the criteria below.
            |
            |Folder: ${work.folder}
            |Commits made there since the work began, by this agent or another: $commits
            |Files changed and not committed: $files
            |
            |Criteria:
            |${list.joinToString("\n|")}
            |
            |Check it yourself. Read the files and run the tests. What the other agent, its notes or its commit messages say is not evidence.
            |Change nothing: do not edit files, commit, push or fix anything.
            |
            |Reply in exactly this form, with one entry for each criterion. The evidence is what you saw: a file and line, or a command and its result. Write "can't tell" when you could not check it.
            |
            |CHECK $id
            |${form.replace("\n", "\n|")}
            """.trimMargin() + asked?.let { m ->
                "\n\nThe message the other agent was given:\n" + (if (m.length > MESSAGE_MAX) m.take(MESSAGE_MAX) + "…" else m)
                    .lines().joinToString("\n") { "> $it" }
            }.orEmpty(),
        )
    }

    private val ENTRY = Regex("""^[\s>#*_-]*(\d{1,2})[.)][\s*_`]*(.*)$""")
    private val VERDICT = Regex("""^(not[ -]met|met|can(?:['’]?t|not|\s+not)\s+tell)[\s*_`]*(?::\**\s*(.*))?$""", RegexOption.IGNORE_CASE)

    /** What [reply] says about each of [criteria], or null when it is not in the agreed form. */
    fun read(id: String, criteria: List<Criterion>, reply: String): List<Finding>? {
        val lines = reply.lines()
        val head = lines.indexOfLast { isHead(id, it) }
        if (head < 0) return null
        class Said(var verdict: ChallengeVerdict, val evidence: MutableList<String>)
        val said = HashMap<Int, Said>()
        var last = 0
        for (line in lines.drop(head + 1)) {
            val m = ENTRY.matchEntire(line)
            val n = m?.groupValues?.get(1)?.toInt() ?: 0
            val v = m?.groupValues?.get(2)?.let(VERDICT::matchEntire)
            // A numbered list inside the evidence is evidence, unless it gives a verdict or stands where the next entry should.
            if (m == null || n !in 1..criteria.size || v == null && n != last + 1) {
                said[last]?.evidence?.add(line)
                continue
            }
            val word = v?.groupValues?.get(1)?.lowercase()
            val verdict = when {
                word == null -> ChallengeVerdict.UNCLEAR
                word == "met" -> ChallengeVerdict.MET
                word.startsWith("not") -> ChallengeVerdict.NOT_MET
                else -> ChallengeVerdict.CANT_TELL
            }
            val evidence = v?.groupValues?.get(2) ?: m.groupValues[2]
            val before = said[n]
            if (before == null) said[n] = Said(verdict, mutableListOf(evidence))
            else { if (before.verdict != verdict) before.verdict = ChallengeVerdict.UNCLEAR; before.evidence += evidence }
            last = n
        }
        if (said.values.all { it.verdict == ChallengeVerdict.UNCLEAR }) return null
        return criteria.mapIndexed { i, c ->
            val s = said[i + 1] ?: return@mapIndexed Finding(c, ChallengeVerdict.NONE, "")
            val evidence = s.evidence.joinToString("\n").trim().let { if (it.length > EVIDENCE_MAX) it.take(EVIDENCE_MAX) + "…" else it }
            if (s.verdict == ChallengeVerdict.MET && (evidence.none(Char::isLetterOrDigit) || evidence == "<evidence>")) Finding(c, ChallengeVerdict.UNCLEAR, "It said \"met\" and gave no evidence.")
            else Finding(c, s.verdict, evidence)
        }
    }

    private fun isHead(id: String, line: String) = line.trim { !it.isLetterOrDigit() }.equals("CHECK $id", ignoreCase = true)

    /**
     * The reply to check [c] in the checking agent's log, or null when there is none yet. [over]: that agent is at its prompt, so
     * a reply in another form counts too.
     */
    fun reply(c: Challenge, items: List<Item>, over: Boolean): String? {
        val asked = items.indexOfLast { it is UserItem && "CHECK ${c.id}" in it.text }
        val texts = if (asked >= 0) items.drop(asked + 1).takeWhile { it !is UserItem }.filterIsInstance<TextItem>().map { it.text }
            // The start of the log can be cut off, or the question went as a file.
            else listOfNotNull(items.lastOrNull { it is TextItem && read(c.id, c.criteria, it.text) != null }).map { (it as TextItem).text }
        val whole = texts.joinToString("\n")
        val found = if (read(c.id, c.criteria, whole) != null) whole.lines().let { l -> l.drop(l.indexOfLast { isHead(c.id, it) }) }.joinToString("\n")
            else texts.lastOrNull { it.isNotBlank() }?.takeIf { over } ?: return null
        return redactSecrets(found).let { if (it.length > ANSWER_MAX) it.take(ANSWER_MAX) + "…" else it }
    }

    /** "2 met, 1 not met" */
    fun counts(findings: List<Finding>): String = ChallengeVerdict.entries.mapNotNull { v ->
        findings.count { it.verdict == v }.takeIf { it > 0 }?.let { "$it ${v.label.replaceFirstChar(Char::lowercase)}" }
    }.joinToString(", ")

    /** The points that are not met, as the one message to the agent that did the work, or null when there are none. */
    fun back(checker: String, findings: List<Finding>): String? {
        val open = findings.filter { it.verdict == ChallengeVerdict.NOT_MET }.ifEmpty { return null }
        val points = open.mapIndexed { i, f ->
            "${i + 1}. ${f.criterion.text}" + (if (f.criterion.late) " (new: you were not given this one before)" else "") + "\n" +
                f.evidence.ifEmpty { "(no evidence given)" }.lines().joinToString("\n") { "> $it" }
        }
        return redactSecrets((listOf("Another agent ($checker) checked your work and says that these points are not met. It can be wrong, so look at " +
            "each one yourself before you change anything.") + points).joinToString("\n\n"))
    }

    fun toJson(all: List<DoneWhen>): String = JSONArray(all.map { d ->
        JSONObject().put("id", d.id).put("at", d.at).putOpt("about", d.about).putOpt("agent", d.agent).putOpt("session", d.session)
            .putOpt("terminal", d.terminal).put("during", d.during).put("criteria", list(d.criteria)).putOpt("challenge", d.challenge?.let { c ->
                JSONObject().put("id", c.id).put("pane", c.pane).putOpt("agent", c.agent).put("name", c.name).putOpt("terminal", c.terminal)
                    .put("at", c.at).put("criteria", list(c.criteria)).putOpt("answer", c.answer)
            })
    }).toString()

    private fun list(criteria: List<Criterion>) = JSONArray(criteria.map { JSONObject().put("t", it.text).put("at", it.at).put("late", it.late).putOpt("gone", it.gone) })

    fun fromJson(json: String): List<DoneWhen> {
        fun JSONObject.text(k: String) = if (has(k)) getString(k) else null
        fun JSONObject.criteria() = getJSONArray("criteria").let { a -> List(a.length()) { a.getJSONObject(it) } }
            .map { Criterion(it.getString("t"), it.getLong("at"), it.getBoolean("late"), if (it.has("gone")) it.getLong("gone") else null) }
        return JSONArray(json).let { a -> List(a.length()) { a.getJSONObject(it) } }.map { o ->
            DoneWhen(o.getString("id"), o.getLong("at"), o.text("about"), o.text("agent"), o.text("session"), o.text("terminal"), o.criteria(),
                o.getBoolean("during"), o.optJSONObject("challenge")?.let { c ->
                    Challenge(c.getString("id"), c.getString("pane"), c.text("agent"), c.getString("name"), c.text("terminal"), c.getLong("at"), c.criteria(), c.text("answer"))
                })
        }
    }
}

/** What was sent and checked, by server and pane, oldest first. */
class DoneWhenBook(private val read: (String) -> String?, private val write: (String, String?) -> Unit) {
    private val states = HashMap<String, MutableState<List<DoneWhen>>>()

    private fun state(place: String) = states.getOrPut(place) {
        mutableStateOf(runCatching { read(place)?.let(Challenges::fromJson) }.getOrNull().orEmpty())
    }

    fun of(place: String): List<DoneWhen> = state(place).value

    /** Adds [d], or puts it in place of the one with its id. */
    fun put(place: String, d: DoneWhen) {
        val all = of(place)
        val next = if (all.any { it.id == d.id }) all.map { if (it.id == d.id) d else it } else (all + d).takeLast(KEPT)
        state(place).value = next
        write(place, Challenges.toJson(next))
    }

    companion object {
        /** shortcut: the last ten of a pane are kept, and those of a closed pane stay; drop them by age if the file gets big. */
        const val KEPT = 10
        fun place(server: String, pane: String) = "$server|$pane"
    }
}
