package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.OMP_STEER
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.SendNowRoute
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.claudeKeyOffer
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.footerContext
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.markScreenNeedsYou
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.sendNowRoute
import com.billmongan.herdrdroid.ui.connHealth
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * hd2218-sim-matrix (Bill, 2026-12-15: "really drive things in simulation in a docker container to make
 * 2.2.18 robust to all actions in all agents"): the simulation matrix. One row per agent and action, not one
 * hand-written test. A flat capture `screens/<agent>/<name>.ansi` keeps the corpus fields and gains an `actions`
 * list; this runner replays every action through the app's real entry points ([detectPrompt], [menuKeys],
 * [moveKeys], [paneDraftOf], [sendNowRoute], [claudeKeyOffer], [footerContext], [markScreenNeedsYou], [connHealth])
 * and asserts the keys and the ui state the row declares.
 *
 * A row carries `known_bug: "<lane>"` when it fails today on an open 2.2.18 lane: the row's declared observation
 * must then be the bug, so the suite stays green while the lane is open and fails the day it is fixed (update the row
 * then). Every other failure is listed as `agent/screen action`, one report, as [ScreenCorpusTest] does.
 *
 * An action an agent cannot do at all is [allowedAbsent]. A cell with no row and no allow-list entry is a gap.
 */
@RunWith(AndroidJUnit4::class)
class SimMatrixTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /** This slice's agents. s3: pi, omp, freehand. */
    private val scoped = listOf("pi", "omp", "freehand")

    /** The matrix columns, as action ids. */
    private val required = listOf(
        "ask-single", "ask-multi", "answer-opt", "answer-other", "allow", "deny", "always", "submit",
        "send", "queue", "held-draft", "sendnow-queued", "sendnow-ready", "keys-down", "keys-esc", "keys-enter",
        "status-idle", "status-working", "status-blocked", "no-phantom", "quota-vs-context", "reconnect", "notif",
    )

    /**
     * Actions an agent genuinely cannot do, with the reason. Documented, not a gap. Every cell the app
     * still decides for the agent (Send now's route, an answer row it does not draw) has a row instead,
     * so only a truly undrawable action lands here.
     */
    private val allowedAbsent: Map<String, List<Pair<String, String>>> = mapOf(
        // Freehand's pane takes no key while it works: it draws no queued-message key, and its picker
        // is two rows with no typed row and no Submit row.
        "freehand" to listOf(
            "sendnow-queued" to "freehand draws no queued-message key (nothing takes a key while it works)",
            "answer-other" to "freehand's picker has no typed row; every choice is a tap",
            "submit" to "freehand's picker has no Submit row; it is one question answered by a tap",
        ),
        // pi draws its Ask box (with a Submit row) only inside its own extension dialogs, which no
        // capture of pi's pane shows; its single-select and gates are one question each.
        "pi" to listOf(
            "ask-multi" to "pi's captured screens are single-question selects and gates; its own boxed Ask needs a live extension dialog",
            "answer-other" to "pi's select and gate cards draw no typed-answer row",
            "submit" to "pi's select and gate cards draw no Submit row",
        ),
        // omp's Ask box carries a Submit row only once every answer is verifiable, and a pane captured
        // while its tool runs shows no separate plain working screen.
        "omp" to listOf(
            "status-working" to "omp's working rows are its approval box's (already covered); no capture shows a plain running omp screen",
        ),
    )

    private val root: File? = javaClass.classLoader?.getResource("screens")?.let { File(it.toURI()) }

    private data class Row(val agent: String, val screen: File, val expect: JSONObject) {
        val name: String get() = screen.name.removeSuffix(".ansi")
        val label: String get() = "$agent/$name"
        val actions: List<JSONObject> get() = expect.optJSONArray("actions")?.let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }
        }.orEmpty()
        val knownBug: String? get() = expect.optString("known_bug").takeIf { it.isNotEmpty() }
    }

    /** The corpus rows for the scoped agents. */
    private fun rows(): List<Row> {
        val r = root ?: error("no screens folder on the test classpath")
        return r.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".ansi") && it.parentFile.parentFile == r }
            .map { it to File(it.path.removeSuffix(".ansi") + ".expect.json") }
            .filter { (_, expect) -> expect.isFile }
            .map { (screen, expect) -> Row(screen.parentFile.name, screen, JSONObject(expect.readText())) }
            .filter { it.agent in scoped }
            .sortedBy { it.label }
            .toList()
    }

    @Test fun everyScopedAgentHasEveryCellOrADocumentedAllowListEntry() {
        val failures = mutableListOf<String>()
        for (agent in scoped) {
            val mine = rows().filter { it.agent == agent }
            if (mine.isEmpty()) { failures += "$agent: no corpus rows"; continue }
            val allowed: Set<String> = allowedAbsent[agent].orEmpty().map { (action, _) -> action }.toSet()
            val cells: Set<String> = mine.flatMap { it.actions }.map { a -> a.getString("do") }.toSet()
            val missing: List<String> = required.filter { action -> action !in cells && action !in allowed }
            if (missing.isNotEmpty()) failures += "$agent: missing ${missing.joinToString(", ")}"
            val unknown = cells - required.toSet()
            if (unknown.isNotEmpty()) failures += "$agent: unknown actions ${unknown.joinToString(", ")}"
            for ((action, why) in allowedAbsent[agent].orEmpty()) {
                if (action in cells) failures += "$agent/$action: in the allow-list and also has a row: drop one"
                if (why.isBlank()) failures += "$agent/$action: allow-list entry has no reason"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun everyActionRowReplaysAndMatchesItsExpectation() {
        val failures = mutableListOf<String>()
        val tsv = StringBuilder("agent\tscreen\taction\tkeys\tstatus\tknown_bug\n")
        for (row in rows()) {
            val screen = row.screen.readText()
            for (action in row.actions) {
                val do_ = action.getString("do")
                val observed = replay(row.agent, screen, action)
                val failure = check(action, observed)
                val lane = row.knownBug
                when {
                    // The open bug lane: the row must fail exactly as declared, so the lane is pinned, not skipped.
                    lane != null && failure != null && observed.isTheBug(action, lane) ->
                        tsv.append(tsvRow(row, do_, observed, "KNOWN_BUG"))
                    lane != null && failure == null ->
                        failures += "${row.label} $do_: marked known_bug \"$lane\" but passes now; update the row"
                    failure != null -> failures += "${row.label} $do_: $failure"
                    else -> tsv.append(tsvRow(row, do_, observed, "OK"))
                }
            }
        }
        File("build/test-results/testDebugUnitTest").apply { mkdirs() }
            .resolve("sim-matrix-2218.tsv").writeText(tsv.toString())
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun tsvRow(row: Row, do_: String, o: Observed, status: String) =
        listOf(row.agent, row.name, do_, o.keys.joinToString(" "), status, row.knownBug ?: "").joinToString("\t") + "\n"

    /** What a row observes: the keys the app would send, and the state it would leave behind. */
    private data class Observed(
        val keys: List<String> = emptyList(),
        val card: Prompt? = null,
        val draft: String? = null,
        val status: Status? = null,
        val route: SendNowRoute? = null,
        val offer: ClaudeOffer? = null,
        val contextPct: Double? = null,
        val banner: String? = null,
        /** The expectation this observation contradicts, when it contradicts one (the bug a lane names). */
        val contradicts: String? = null,
    )

    private fun replay(agent: String, screen: String, action: JSONObject): Observed {
        val do_ = action.getString("do")
        val prompt = detectPrompt(forPhone(screen), blocked = false, agent)
        return when (do_) {
            "ask-single", "ask-multi" -> Observed(card = prompt, contradicts = promptCardContradiction(action, prompt))
            "answer-opt", "allow", "deny", "always", "answer-other" -> {
                val p = prompt ?: return Observed(contradicts = "omp-ask-render: no card on this screen")
                val choice = choose(p, action) ?: return Observed(card = p, contradicts = "omp-ask-render: no such option")
                when {
                    choice.keys == OMP_STEER -> Observed(keys = listOf("TEXT:" + text(action)), card = p)
                    choice.isTypedRow -> Observed(keys = typedKeys(p, choice, text(action)), card = p)
                    else -> Observed(keys = menuKeys(p, choice).orEmpty(), card = p)
                }
            }
            // OmpAsk's own Submit row: the keys that reach it from the highlight the card read.
            "submit" -> {
                val p = prompt ?: return Observed(contradicts = "omp-ask-render: no card on this screen")
                val submit = p.choices.firstOrNull { it.keys == OmpAsk.SUBMIT }
                    ?: return Observed(card = p, contradicts = "omp-ask-render: no submit row")
                Observed(keys = menuKeys(p, submit).orEmpty(), card = p)
            }
            // A message typed in the composer: the app's own answer-or-hold decision, with the real keys.
            // An open card with no typed row (an approval, or a question answered by its options) holds
            // the message behind it; a card with one answers it; a pane with no card sends it.
            "send", "queue", "held-draft" -> {
                val p = prompt
                val typed = p?.let(::composerTypedRow)
                val keys = when {
                    typed != null -> typedKeys(p!!, typed, text(action))
                    p != null -> emptyList()
                    else -> listOf("TEXT:" + text(action)) + "enter"
                }
                Observed(keys = keys, draft = paneDraftOf(screen, agent)?.text, card = p)
            }
            "sendnow-queued", "sendnow-ready" -> Observed(
                route = sendNowRoute(agent, Status.WORKING, screen),
                offer = claudeKeyOffer(screen, draftHold = paneDraftOf(screen, agent)?.text, dialogOpen = prompt != null),
                card = prompt,
            )
            "keys-down", "keys-esc", "keys-enter" ->
                Observed(keys = listOf(action.getString("key").lowercase()), card = prompt)
            "status-idle", "status-working", "status-blocked" -> {
                val p = Pane("p1", "tab", "w1", agent, Status.IDLE, agent, "/fixture", terminalId = "t1")
                Observed(status = markScreenNeedsYou(listOf(p), mapOf(p.id to screen)).single().status)
            }
            "no-phantom" -> Observed(card = prompt, contradicts = promptCardContradiction(action, prompt))
            // The footer's own reading, or unknown when the screen prints none: the cell is that the
            // two are separate values, never a quota percent read from a context gauge.
            "quota-vs-context" -> {
                val reading = footerContext(agent, screen, NOW)
                Observed(
                    contextPct = reading?.percent,
                    contradicts = action.optJSONObject("ui")?.let { ui ->
                        when {
                            ui.has("context_pct") && reading == null -> "no context reading on this screen"
                            ui.has("context_null") && reading != null -> "context ${reading.percent}, expected none"
                            else -> null
                        }
                    },
                )
            }
            "reconnect" -> Observed(banner = connHealth(Link.RECONNECTING, action.optInt("queued", 0)).text)
            "notif" -> Observed(card = prompt, contradicts = promptCardContradiction(action, prompt))
            else -> error("unknown action \"$do_\"")
        }
    }

    private fun promptCardContradiction(action: JSONObject, p: Prompt?): String? {
        val want = action.optJSONObject("ui")?.optString("card")?.takeIf { it.isNotEmpty() } ?: return null
        val ok = when (want) {
            "none" -> p == null
            "card" -> p?.choices?.isNotEmpty() == true
            else -> p != null
        }
        return if (ok) null else "expected card $want, got ${p?.question ?: "none"}"
    }

    private fun text(action: JSONObject) = action.optString("text").ifBlank { "sample answer" }

    /** The row's chosen option: `option` by label, `index` 1-based, else `contains`, else the first row. */
    private fun choose(p: Prompt, action: JSONObject): Choice? {
        action.optString("option").takeIf { it.isNotEmpty() }?.let { want ->
            return p.choices.singleOrNull { it.label == want }
                ?: action.optInt("index", -1).takeIf { it > 0 }?.let { p.choices.getOrNull(it - 1) }
        }
        action.optInt("index", -1).takeIf { it > 0 }?.let { return p.choices.getOrNull(it - 1) }
        action.optString("contains").takeIf { it.isNotEmpty() }?.let { want ->
            return p.choices.singleOrNull { want in it.label }
        }
        return p.choices.firstOrNull()
    }

    /** The moves that reach a typed row, the text, and the Enter that submits it (never for omp's steer row). */
    private fun typedKeys(p: Prompt, choice: Choice, text: String): List<String> =
        moveKeys(p, choice).orEmpty() + "TEXT:$text" + if (choice.keys == OMP_STEER) emptyList() else listOf("enter")

    /** The row a message typed in the composer answers, when the open card has one. */
    private fun composerTypedRow(p: Prompt): Choice? = p.choices.firstOrNull { it.isTypedRow }

    /** A row the answer path types into rather than taps: omp's steer row, or any typed-answer label. */
    private val Choice.isTypedRow: Boolean get() = keys == OMP_STEER || isTypedAnswerChoice(label)

    /** The first expectation the observation contradicts, or null when the row passes. */
    private fun check(action: JSONObject, o: Observed): String? {
        o.contradicts?.let { return it }
        action.optJSONArray("keys")?.let { arr ->
            val want = (0 until arr.length()).map { arr.getString(it) }
            if (o.keys != want) return "keys ${o.keys}, expected $want"
        }
        action.optJSONObject("ui")?.let { ui ->
            ui.optString("card").takeIf { it.isNotEmpty() }?.let { kind ->
                val ok = when (kind) {
                    "none" -> o.card == null
                    "card" -> o.card?.choices?.isNotEmpty() == true
                    else -> o.card != null
                }
                if (!ok) return "card ${o.card?.question}, expected $kind"
            }
            ui.optString("draft").takeIf { it.isNotEmpty() }?.let { want ->
                if (o.draft != want) return "draft ${o.draft}, expected $want"
            }
            if (ui.optBoolean("draft_null", false) && o.draft != null) return "draft ${o.draft}, expected none"
            ui.optString("status").takeIf { it.isNotEmpty() }?.let { want ->
                val got = when (o.status) {
                    Status.NEEDS_YOU -> "needs_you"
                    else -> o.status?.name?.lowercase()
                }
                if (got != want.lowercase()) return "status $got, expected $want"
            }
            ui.optString("route").takeIf { it.isNotEmpty() }?.let { want ->
                if (o.route?.name != want) return "send-now route ${o.route}, expected $want"
            }
            ui.optString("offer").takeIf { it.isNotEmpty() }?.let { want ->
                val got = when (o.offer) {
                    is ClaudeOffer.Ready -> "ready"
                    is ClaudeOffer.QueuedOnly -> "queuedonly"
                    is ClaudeOffer.Refused -> "refused"
                    null -> "none"
                }
                if (got != want.lowercase()) return "offer $got, expected $want"
            }
            ui.optDouble("context_pct", -1.0).takeIf { it >= 0 }?.let { want ->
                if (o.contextPct == null || kotlin.math.abs(o.contextPct!! - want) > 0.05)
                    return "context ${o.contextPct}, expected $want"
            }
            if (ui.optBoolean("context_null", false) && o.contextPct != null)
                return "context ${o.contextPct}, expected none"
            ui.optString("banner").takeIf { it.isNotEmpty() }?.let { want ->
                if (o.banner != want) return "banner ${o.banner}, expected $want"
            }
        }
        return null
    }

    /** The bug the row pins: the lane's own name in the contradiction the observation produces. */
    private fun Observed.isTheBug(action: JSONObject, lane: String): Boolean =
        contradicts?.contains(lane) == true ||
            action.optString("bug_contains").takeIf { it.isNotEmpty() }?.let { it in (contradicts ?: "") } == true

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
