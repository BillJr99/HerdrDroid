package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * A simulated Oh My Pi Ask in a box of [height] rows, drawn as the captured one: a wrapped option goes on four columns in,
 * a scroll bar at the right, the highlight always in view, Submit after the notes, and the question folded while Submit has it.
 */
internal class OmpTallSim(val lead: List<String>, val question: String, val options: List<String>, val notes: List<String> = emptyList(),
    val height: Int = 12, val head: String = "Ask", val boxes: Boolean = false, val inner: Int = 86,
    /** The first choice brings the question over it into view, as captured; false: only the choice itself. */
    val showsQuestion: Boolean = true) {
    var cursor = 0
    val picked = mutableSetOf(0)
    var other = ""
    var top = 0
    var submitted: String? = null
    /** Every key it got, and whether Submit ever had the highlight. */
    val keys = mutableListOf<String>()
    var onSubmit = false
    private val all get() = options + ("Other: " + if (other.isEmpty()) (if (cursor == options.size) " type your own" else "type your own") else other)

    private fun wrap(s: String, first: String, next: String): List<String> {
        val out = mutableListOf<String>(); var line = first; var bare = true
        for (w in s.split(" ")) {
            if (!bare && line.length + 1 + w.length > inner) { out += line; line = next + w } else line += (if (bare) "" else " ") + w
            bare = false
        }
        return out + line
    }

    private fun rows(): Pair<List<String>, IntRange> {
        val out = mutableListOf<String>()
        lead.forEach { p -> out += if (p.startsWith("• ")) wrap(p.drop(2), "• ", "  ") else wrap(p, "", ""); out += "" }
        out += wrap(question, "", "")
        var focus = 0..0
        all.forEachIndexed { i, o ->
            val dot = if (boxes) (if (i in picked) "☑" else "☐") else if (i in picked) "◉" else "○"
            val r = wrap(o, (if (i == cursor) "❯ " else "  ") + "$dot ", "    ")
            if (i == cursor) focus = (if (i == 0 && showsQuestion) out.size - wrap(question, "", "").size else out.size) until out.size + r.size
            out += r
        }
        out += ""
        notes.forEach { out += wrap(it, "", ""); out += "" }
        if (cursor == all.size) focus = out.size..out.size
        out += if (cursor == all.size) "❯ Submit" else "  Submit"
        return out to focus
    }

    fun frame(): String {
        val (rows, focus) = rows()
        top = top.coerceIn((focus.last - height + 2).coerceIn(0, focus.first), focus.first).coerceIn(0, (rows.size - height).coerceAtLeast(0))
        val view = rows.drop(top).take(height)
        val scrolls = rows.size > height
        val thumb = if (!scrolls) 0..-1 else (top * height / rows.size).let { it..(it + height * height / rows.size).coerceAtMost(height - 1) }
        val body = view.mapIndexed { i, r -> "│ " + r.padEnd(inner + 1) + (if (!scrolls) "  " else if (i in thumb) "█ " else "│ ") + "│" }
        return ("\n╭─ $head " + "─".repeat(inner - head.length) + "──╮\n" + body.joinToString("\n") + "\n╰" + "─".repeat(inner + 4) + "╯\n\n" +
            "  ⎋ Choosing the slot\n ❓ 2m > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n")
    }

    /** Text goes into the highlighted Other row and marks it (captured in Oh My Pi 19.3). */
    fun type(text: String): String {
        if (cursor == options.size) { other += text; picked.clear(); picked += cursor }
        return frame()
    }

    fun key(k: String): String {
        k.split(" ").filter { it.isNotEmpty() }.forEach {
            keys += it
            when (it) {
                "up" -> cursor = (cursor - 1).coerceAtLeast(0)
                "down" -> cursor = (cursor + 1).coerceAtMost(all.size)
                "enter" -> { submitted = if (cursor == options.size) "Other: $other" else options.getOrNull(cursor) ?: "submit"; return DONE }
            }
            if (cursor == all.size) onSubmit = true
        }
        return frame()
    }

    companion object { const val DONE = "● Thanks, going on.\n\n ❓ 2m > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n" }
}

/** 2.2.33 (the user: "says the question list is scrolled and doesn't render"): an Oh My Pi Ask taller than its box. */
class OmpAskTall2233Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd2233-tall/omp/$n")) { n }.readText().replace("\r", "")
    private val views = listOf("visible", "down1", "down2", "down3").map { cap("$it.txt") }
    private val c1 = "C1 \"Packet\", screen 31. C1/C2/C7/C9/C10/C17 are free; 31 is the first free number after 30."
    private val c3f = "C3f \"Packet\", screen 31. Keeps it in the APRS group after C3e; C3f is the next free suffix."
    private val c21 = "C21 \"Packet\", screen 31. A fresh C number, leaving the C3 group's order as it is."
    private val lead = listOf(
        "M5 slice 3 (radio BBS terminal screen) is mine next. The plan (PLAN.md section 7, slice 3) says screen 81 and C3e, but on current origin/master those two ids are taken:",
        "• C3e is the APRS schedule readout (M3, nav.rs:267), and C3d is the car radar. The C3 group has no free suffix.",
        "• The screen-number field has no 81; the highest in use is 38 (20a/27a/28a are the only suffixed ones).",
        "Slice 3's acceptance is \"goldens and key records reviewed\" and the sim's jump list is built from nav::ALL, so the id is a reviewed record, not a detail. Which slot should the Packet screen take?")
    private val note = "I recommend C1: the plan's \"after Car\" was a working-name hint and the C3 group is full, so the first free C slot keeps the id stable and out of anyone else's path."
    private fun esc(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;")
    private fun html(lead: List<String>, legend: String, options: List<String>, type: String = "radio", note: String? = null) = "<form>" +
        lead.joinToString("") { if (it.startsWith("• ")) "<ul><li>${esc(it.drop(2))}</li></ul>" else "<p>${esc(it)}</p>" } +
        "<fieldset><legend>${esc(legend)}</legend>" + options.mapIndexed { i, o -> "<label><input type=\"$type\" name=\"a\" value=\"$i\"${if (i == 0) " checked" else ""}> ${esc(o)}</label>" }.joinToString("") +
        "</fieldset>" + note?.let { "<p>${esc(it)}</p>" }.orEmpty() + "</form>"
    private fun call(html: String) = JSONObject().put("i", "Choosing").put("html", html).toString()

    private fun card(screen: String, agent: String = "omp") = detectPrompt(screen, blocked = true, agent = agent)?.forCard()
    /** Without the Submit row's own button, which sends the choice that is marked. */
    private fun Prompt.labels() = choices.map { it.label }.filter { it != OmpAsk.SUBMIT_LABEL }
    private val whole = listOf(c1, c3f, c21, "Other: type your own", OmpAsk.CANCEL_LABEL)

    @Before fun fresh() { OmpAskWhole.clear(); PromptMemo.clear() }
    @After fun after() = fresh()

    /** Steps through [frames] as the captured pane did; returns the read and every key. */
    private fun scan(frames: List<String>, start: Int): Triple<OmpAsk.Dialog?, List<String>, Int> = runBlocking {
        var at = start; val keys = mutableListOf<String>()
        val d = OmpAskScan.read(frames[start], { k, shown -> assertEquals(frames[at], shown); keys += k; at += if (k == "up") -1 else 1; true }, { frames.getOrNull(at) })
        Triple(d, keys, at)
    }
    private fun scan(sim: OmpTallSim, onKey: (Int) -> Unit = {}): OmpAsk.Dialog? = runBlocking {
        var n = 0
        OmpAskScan.read(sim.frame(), { k, _ -> onKey(++n); sim.key(k); true }, { sim.frame() })
    }

    // ---- the captured question ----

    @Test fun beforeTheRestIsReadTheCardShowsTheRowsAndOffersNoChoice() {
        for (screen in listOf(views[0], cap("visible.ansi"))) for (agent in listOf("omp", "pi")) {
            val p = checkNotNull(card(if (screen == views[0]) screen else sanitizeLivePaneText(stripUntrustedAnsi(screen)), agent))
            assertTrue(p.ompPart)
            assertEquals("Packet screen id", p.question)
            assertTrue("an incomplete list is never offered", p.choices.isEmpty() && p.terminalReview)
            val rows = p.region.orEmpty()
            assertTrue(rows.any { "C1 \"Packet\"" in it } && rows.any { "C3f \"Packet\"" in it } && rows.none { '█' in it || it.endsWith("│") })
        }
    }

    @Test fun theLogGivesTheWholeCardOnEveryViewWithTheLiveHighlight() {
        assertTrue(OmpAskWhole.learn(checkNotNull(OmpAskWhole.ofLog(call(html(lead, "Packet screen id", listOf(c1, c3f, c21), note = note)))), fromLog = true))
        views.forEachIndexed { i, v ->
            val p = checkNotNull(card(v))
            assertFalse("$i", p.ompPart); assertFalse(p.terminalReview); assertTrue(p.movesThenConfirms)
            assertEquals(whole, p.labels())
            assertEquals("${i + 1}", p.selected)
            assertEquals(lead + note, p.parts!!.blocks.drop(1).map { it.text })
        }
    }

    @Test fun theViewsGiveTheSameCardAndTheHighlightGoesBack() {
        for (start in views.indices) {
            OmpAskWhole.clear()
            val (d, keys, at) = scan(views, start)
            assertNotNull("$start", d)
            assertEquals(start, at)
            assertTrue(keys.all { it == "up" || it == "down" })
            OmpAskWhole.learn(d!!, fromLog = false)
            val p = checkNotNull(card(views[start]))
            assertEquals(whole, p.labels())
            assertEquals("${start + 1}", p.selected)
            // Only the views from the top show all of the text above it.
            if (start < 2) assertEquals(lead + note, p.parts!!.blocks.drop(1).map { it.text })
        }
    }

    @Test fun theLogAndTheViewsTogetherAreOneQuestion() {
        OmpAskWhole.learn(scan(views, 0).first!!, fromLog = false)
        OmpAskWhole.learn(checkNotNull(OmpAskWhole.ofLog(call(html(lead, "Packet screen id", listOf(c1, c3f, c21), note = note)))), fromLog = true)
        assertEquals(whole, checkNotNull(card(views[0])).labels())
    }

    /** Submit has the highlight and the box is whole: nothing is cut, and the card offers what Enter there would send. */
    @Test fun onSubmitTheFoldedBoxIsReadWhole() {
        val p = checkNotNull(card(cap("down4.txt")))
        assertFalse(p.terminalReview)
        assertEquals("Submit all answers?", p.question)
        assertEquals(listOf(OmpAsk.SUBMIT_LABEL, OmpAsk.CANCEL_LABEL), p.choices.map { it.label })
    }

    @Test fun theKeysOfEachChoiceStartFromTheLiveRow() {
        OmpAskWhole.learn(scan(views, 0).first!!, fromLog = false)
        for ((i, v) in views.withIndex()) {
            val p = checkNotNull(card(v))
            for (want in 0..2) assertEquals(List(kotlin.math.abs(want - i)) { if (want > i) "down" else "up" } + "enter", menuKeys(p, p.choices[want]))
        }
        assertTrue(chosenRowFocused(card(views[0])!!, card(views[2])!!, card(views[0])!!.choices[2]))
        assertFalse(chosenRowFocused(card(views[0])!!, card(views[1])!!, card(views[0])!!.choices[2]))
    }

    // ---- simulated boxes ----

    private val many = (1..14).map { "Option number $it with its own words" }

    @Test fun twoMarksInTheTextAreNotAScrollbar() {
        val sim = OmpTallSim(emptyList(), "Show the symbol?", listOf("Keep", "Skip"))
        val frame = sim.frame().lines().mapIndexed { i, row ->
            when (i) {
                2 -> "│ Show the symbol █│"
                3 -> "│ ❯ ◉ Keep this ││"
                else -> row
            }
        }.joinToString("\n")
        val box = checkNotNull(OmpAsk.box(frame))
        assertFalse(box.scrolled)
        assertEquals("Show the symbol █", box.rows.first())
    }

    @Test fun aShortQuestionWithALongListIsReadWhole() {
        for (start in listOf(0, 6, 13, 14)) for (height in listOf(6, 9, 14)) {
            OmpAskWhole.clear()
            val sim = OmpTallSim(emptyList(), "Which one is next?", many, height = height).apply { cursor = start }
            assertTrue(checkNotNull(card(sim.frame())).ompPart)
            val d = checkNotNull(scan(sim)) { "start $start height $height" }
            assertEquals(start, sim.cursor)
            assertFalse(sim.onSubmit)
            assertFalse("enter" in sim.keys)
            OmpAskWhole.learn(d, false)
            val p = checkNotNull(card(sim.frame()))
            assertEquals("start $start height $height", many + "Other: type your own" + OmpAsk.CANCEL_LABEL, p.labels())
            assertEquals("Which one is next?", p.question)
            assertEquals("${start + 1}", p.selected)
        }
    }

    @Test fun aLongQuestionWithAShortListIsReadWhole() {
        val text = (1..12).map { "Paragraph $it tells what the choice is about, in words long enough to need a second row on this screen." }
        for (start in 0..2) {
            OmpAskWhole.clear()
            val sim = OmpTallSim(text, "Keep the old name?", listOf("Keep the old one", "Take the new one"), height = 8).apply { cursor = start }
            val d = checkNotNull(scan(sim)) { "$start" }
            OmpAskWhole.learn(d, false)
            val p = checkNotNull(card(sim.frame()))
            assertEquals(listOf("Keep the old one", "Take the new one", "Other: type your own", OmpAsk.CANCEL_LABEL), p.labels())
            assertEquals("$start", start, sim.cursor)
            assertTrue(p.parts!!.blocks.any { it.text == OmpAskScan.MORE_ABOVE })
        }
        // The log has all of it.
        OmpAskWhole.clear()
        OmpAskWhole.learn(OmpAskWhole.ofLog(call(html(text, "Keep the old name?", listOf("Keep the old one", "Take the new one"))))!!, true)
        val p = checkNotNull(card(OmpTallSim(text, "Keep the old name?", listOf("Keep the old one", "Take the new one"), height = 8).apply { cursor = 1 }.frame()))
        assertEquals(text, p.parts!!.blocks.drop(1).map { it.text })
    }

    @Test fun checkboxesKeepTheirTicks() {
        val sim = OmpTallSim(emptyList(), "Which of these ship?", many, height = 7, boxes = true).apply { picked.clear(); picked += listOf(1, 11) }
        OmpAskWhole.learn(checkNotNull(scan(sim)), false)
        val p = checkNotNull(card(sim.frame()))
        assertTrue(p.multi)
        assertEquals(listOf(1, 11), p.choices.indices.filter { p.choices[it].label.startsWith("[x]") })
        // The log alone does not know the ticks that are out of sight.
        OmpAskWhole.clear()
        OmpAskWhole.learn(OmpAskWhole.ofLog(call(html(emptyList(), "Which of these ship?", many, "checkbox")))!!, true)
        assertTrue(checkNotNull(card(sim.frame())).ompPart)
    }

    /** The older numbered layout, two questions: only the open one is read, and nothing is said of the other's answer. */
    @Test fun aNumberedQuestionIsReadToo() {
        val fruit = listOf("Apple - Crisp, sweet-tart flesh with a satisfying crunch.", "Pear - Buttery, juicy texture with delicate floral sweetness, best eaten out of hand.", "Plum - Juicy from skin to stone.")
        val sim = OmpTallSim(emptyList(), "Q1: Which fruit?", fruit, height = 5, head = "Ask · 0 of 2 answered", inner = 53).apply { picked.clear() }
        val d = checkNotNull(scan(sim))
        assertEquals(2, d.questions.size)
        OmpAskWhole.learn(d, false)
        val p = checkNotNull(card(sim.frame()))
        assertEquals("1. Which fruit?", p.question)
        assertEquals(fruit + "Other: type your own" + OmpAsk.CANCEL_LABEL, p.choices.map { it.label })
    }

    /** With two questions the log's marks are not the screen's: nothing is offered to submit. */
    @Test fun theOtherQuestionsAnswersAreNotGuessed() {
        val fields = listOf("Which bed?" to many, "Which day?" to listOf("Monday", "Tuesday")).joinToString("") { (q, o) -> html(emptyList(), q, o).removePrefix("<form>").removeSuffix("</form>") }
        OmpAskWhole.learn(OmpAskWhole.ofLog(call("<form>$fields</form>"))!!, true)
        val p = checkNotNull(card(OmpTallSim(emptyList(), "Which bed?", many, height = 7, head = "Ask · 2 of 2 answered").frame()))
        assertFalse(p.ompPart)
        assertEquals(many + "Other: type your own" + OmpAsk.CANCEL_LABEL, p.choices.map { it.label })
    }

    @Test fun fromSubmitTheReadGoesBackUpToTheChosenRow() {
        val sim = OmpTallSim(emptyList(), "Which one is next?", many, listOf("A note under it."), height = 8).apply { picked.clear(); picked += 3; cursor = many.size + 1 }
        assertNotNull(scan(sim))
        assertEquals(3, sim.cursor)
        assertFalse("enter" in sim.keys)
    }

    /** The question never comes into view: nothing is guessed, and the highlight still goes back. */
    @Test fun aReadThatCannotReachTheQuestionPutsTheHighlightBack() {
        val sim = OmpTallSim(emptyList(), "Which one is next?", many, height = 6, showsQuestion = false).apply { cursor = 9 }
        assertNull(scan(sim))
        assertEquals(9, sim.cursor)
        assertFalse("enter" in sim.keys || sim.onSubmit)
    }

    @Test fun theReadStopsWhenTheScreenIsNotItsOwn() {
        val sim = { OmpTallSim(emptyList(), "Which one is next?", many, height = 8) }
        // Somebody at the computer moves the highlight away, the question ends, or another one comes up.
        for (end in listOf<(OmpTallSim) -> String>({ s -> s.cursor = 0; s.frame() }, { OmpTallSim.DONE },
            { OmpTallSim(emptyList(), "Another one?", many.map { it.reversed() }, height = 8).frame() })) {
            val s = sim(); var n = 0
            val d = runBlocking { OmpAskScan.read(s.frame(), { k, _ -> n++; s.key(k); true }, { if (n < 4) s.frame() else end(s) }) }
            assertNull(d)
            assertEquals(4, n)
        }
        val s = sim(); var asked = 0
        assertNull(runBlocking { OmpAskScan.read(s.frame(), { _, _ -> asked++; false }, { s.frame() }) })
        assertEquals("a refused key is not repeated", 1, asked)
    }

    /** A question kept from before never lends its choices to another one. */
    @Test fun anotherQuestionsChoicesAreNeverShown() {
        val a = OmpTallSim(emptyList(), "Which one is next?", many, height = 8)
        OmpAskWhole.learn(scan(a)!!, false)
        for (b in listOf(
            OmpTallSim(emptyList(), "Which one is last?", many, height = 8),
            OmpTallSim(emptyList(), "Which one is next?", many.map { "$it too" }, height = 8),
            OmpTallSim(emptyList(), "Which one is next?", many, height = 8, head = "Ask · 0 of 2 answered"),
        )) assertTrue(checkNotNull(card(b.frame())).ompPart)
        // Two questions that differ only out of sight: neither is shown as the whole one.
        OmpAskWhole.learn(scan(OmpTallSim(emptyList(), "Which one is next?", many.dropLast(1) + "Something else", height = 8))!!, false)
        assertTrue(checkNotNull(card(OmpTallSim(emptyList(), "Which one is next?", many, height = 8).frame())).ompPart)
    }

    @Test fun theLogFormIsReadOnlyWhenItIsOnlyChoices() {
        assertNull(OmpAskWhole.ofLog(null))
        assertNull(OmpAskWhole.ofLog("not json"))
        assertNull(OmpAskWhole.ofLog(call("<form><p>Name?</p><input type=\"text\" name=\"n\"></form>")))
        assertNull(OmpAskWhole.ofLog(call(html(emptyList(), "Q?", listOf("a", "b")).replace("</form>", "<textarea></textarea></form>"))))
        assertNull(OmpAskWhole.ofLog(call("<p>Only words</p>")))
        val d = OmpAskWhole.ofLog(call("<form><h3>Pick &amp; go</h3><fieldset><legend>First &#8212; one?</legend><label><input type='radio' name='a'>x &lt; y</label><label><input type='radio' name='a' checked> <b>bold</b> z</label></fieldset>" +
            "<fieldset><legend>Second?</legend><label><input type=checkbox name=b>1</label><label><input type=checkbox name=b>2</label></fieldset></form>"))!!
        assertEquals(listOf("Pick & go"), d.lead)
        assertEquals(listOf("x < y", "bold z", "Other: type your own"), d.questions[0].options)
        assertEquals(listOf(1), d.questions[0].picks)
        assertEquals("First \u2014 one?", d.questions[0].text)
        assertTrue(d.questions[1].boxes)
        assertEquals(2, d.total)
    }
}
