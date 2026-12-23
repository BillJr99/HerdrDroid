package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.CardMatrix2215
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.shownChoiceLabel
import com.billmongan.herdrdroid.herdr.shownChoices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 2.2.15 (the user, 2026-12-04: "... rendering them properly in chat view please fix for all agents"): every answerable
 * card of [CardMatrix2215] drawn by the Chat view's question and card at a phone width. Each card must draw every word
 * of its question and of each option's label and description, no text may be cut (no overflow, no ellipsis), every
 * option must be its own button (no two options in one button), and a tap on each button must hand the card exactly
 * that option (no dead button). A TSV of the results goes to build/test-results/.
 */
abstract class CardRender2215Base(private val width: String) {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun alnum(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun words(s: String) = s.split(Regex("""\s+""")).map(::alnum).filter { it.isNotEmpty() }

    private fun texts(n: SemanticsNode, out: MutableList<String>) {
        n.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        n.children.forEach { texts(it, out) }
    }

    /**
     * Text drawn cut: a line ends in an ellipsis, a line runs past the width, or the text is taller than the box it is
     * drawn in (a capped height). A text in a scrolling box is laid out whole, so it is not cut.
     */
    private var rootWidth = 0

    private fun overflowing(n: SemanticsNode, out: MutableList<String>) {
        n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get ->
            val results = mutableListOf<TextLayoutResult>()
            get(results)
            results.forEach { r ->
                // The layout's own overflow flags read true for every text under Robolectric (both graphics modes,
                // m3/m4 runs), so the check is geometric: an ellipsis, or a text drawn past the screen's edges.
                val b = n.boundsInRoot
                val why = when {
                    (0 until r.lineCount).any { r.isLineEllipsized(it) } -> "ellipsis"
                    rootWidth > 0 && (b.left < -1f || b.right > rootWidth + 1f) -> "off-screen ${b.left.toInt()}..${b.right.toInt()} of $rootWidth"
                    else -> null
                }
                if (why != null) out += "$why: " + r.layoutInput.text.text.take(50)
            }
        }
        n.children.forEach { overflowing(it, out) }
    }

    /**
     * The question's words the card is meant to draw: a command's intro line ("Bash command", "Requesting permission
     * for:") is drawn as the command block's own heading and a code fence's language tag as the block, both by design.
     */
    private fun questionWords(q: String): List<String> = q.lines()
        .map { it.replace(Regex("""(?i)^\s*(Requesting permission for|Bash command|Command|Run command|Shell command)\b\s*:?"""), "") }
        .map { it.replace(Regex("""```\S*"""), "").replace(Regex("""(?i)Requesting permission for:?"""), "") }
        .flatMap(::words)

    private fun textsOf(n: SemanticsNode) = mutableListOf<String>().also { texts(n, it) }
    private fun textOf(n: SemanticsNode) = textsOf(n)

    @Test fun everyCardDrawsWholeAndEveryButtonWorks() {
        val cards = runBlocking {
            CardMatrix2215.sources().mapNotNull { s -> CardMatrix2215.card(s)?.takeIf { !it.terminalReview && it.choices.isNotEmpty() }?.let { s to it } }
        }.distinctBy { (_, p) -> p }
        assertTrue("cards: ${cards.size}", cards.size >= 300)
        var shown by mutableStateOf<Pair<String, Prompt>?>(null)
        var tapped: Choice? = null
        var typedTap: Choice? = null
        val expansionKeys = mutableListOf<String>()
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shown?.let { (agent, p) ->
                    PromptQuestion(p, agent = agent, screen = null)
                    PromptCard(p = p, agent = agent, onChoice = { tapped = it }, onKey = { expansionKeys += it }, onTypeAnswer = {}, autoExpand = true,
                        onTypedChoice = { typedTap = it }, onShowTerminal = {})
                }
            }
        }
        val rows = mutableListOf("width\tharness\tcapture\tcheck\tstatus\tdetail")
        val problems = mutableListOf<String>()
        for ((s, p) in cards) {
            rule.runOnIdle { expansionKeys.clear(); shown = s.agent to p }
            rule.waitForIdle()
            val root = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
            rootWidth = root.size.width
            val all = mutableListOf<String>().also { texts(root, it) }
            val drawn = alnum(all.joinToString(" "))
            fun check(name: String, missing: List<String>) {
                val ok = missing.isEmpty()
                rows += "$width\t${s.agent}\t${s.id}\t$name\t${if (ok) "OK" else "GAP"}\t${missing.joinToString(" | ").take(200)}"
                if (!ok) problems += "${s.id} [$width] $name: ${missing.joinToString(" | ").take(200)}"
            }
            check("question", questionWords(p.question).filter { it !in drawn }.distinct())
            // A clipped Grok card requests expansion once and keeps the answers hidden.
            if (p.clipped) {
                val show = mutableListOf<SemanticsNode>()
                fun find(n: SemanticsNode) {
                    if (n.config.getOrNull(SemanticsActions.OnClick) != null && textsOf(n).any { it.startsWith("Show the whole command") }) show += n
                    n.children.forEach(::find)
                }
                find(root)
                check("no-cut", mutableListOf<String>().also { overflowing(root, it) })
                check("buttons", if (show.isEmpty()) emptyList() else listOf("Show the whole command: ${show.size} buttons"))
                check("automatic expansion", if (expansionKeys == listOf("ctrl+f")) emptyList() else expansionKeys.ifEmpty { listOf("no expansion key") })
                continue
            }
            val shownRows = shownChoices(p.answerRows(), p.copilotAsk)
            // The button's own label: the key's number dropped, the tail in quieter text ([optionLabel]).
            fun drawnLabel(c: Choice): String = shownChoiceLabel(p.answerRows(), c, p.copilotAsk).let { l ->
                optionLabel(l.removePrefix("[ ] ").removePrefix("[x] ").removePrefix("[X] ").removePrefix("[✔] ").removePrefix("[✓] "),
                    Color.Black, c.keys).text }
            check("options", shownRows.flatMap { c -> words(drawnLabel(c)).filter { it !in drawn } +
                words(c.description.orEmpty()).filter { it !in drawn } }.distinct())
            check("no-cut", mutableListOf<String>().also { overflowing(root, it) })
            // Buttons: each option's own label is in a button of its own, and that button's tap hands the card that option.
            val labelNodes = mutableListOf<SemanticsNode>()
            fun collect(n: SemanticsNode) {
                val tag = n.config.getOrNull(SemanticsProperties.TestTag)
                if (tag == "choice-label" || tag == "choice-label-focused" || tag == "choice-blocked") labelNodes += n
                n.children.forEach(::collect)
            }
            collect(root)
            fun buttonOf(n: SemanticsNode): SemanticsNode? {
                var at: SemanticsNode? = n
                while (at != null) { if (at.config.getOrNull(SemanticsActions.OnClick) != null) return at; at = at.parent }
                return null
            }
            val dead = mutableListOf<String>()
            val used = mutableMapOf<Int, String>()
            for (c in shownRows) {
                val l = alnum(drawnLabel(c))
                val raw = alnum(c.label)
                // The label node draws the option's label; a blocked button draws the label as it is, then the reason.
                val matches = labelNodes.filter { n -> textOf(n).firstOrNull()?.let { alnum(it) == l || alnum(it) == raw } == true }
                if (matches.size != 1) { dead += "\"${c.label.take(40)}\": ${matches.size} label nodes"; continue }
                val button = buttonOf(matches.single()) ?: run { dead += "\"${c.label.take(40)}\": not in a button"; null } ?: continue
                used.put(button.id, c.label)?.let { other -> dead += "\"${c.label.take(40)}\" shares a button with \"${other.take(40)}\"" }
                if (button.config.getOrNull(SemanticsProperties.Disabled) != null) { dead += "\"${c.label.take(40)}\": disabled"; continue }
                tapped = null; typedTap = null
                rule.runOnIdle { button.config[SemanticsActions.OnClick].action?.invoke() }
                rule.waitForIdle()
                if ((tapped ?: typedTap) != c) dead += "\"${c.label.take(40)}\": tap gave ${(tapped ?: typedTap)?.label?.take(40)}"
            }
            check("buttons", dead)
        }
        File("build/test-results/testDebugUnitTest").apply { mkdirs() }.resolve("cards-render-2215-$width.tsv").writeText(rows.joinToString("\n") + "\n")
        if (problems.isNotEmpty()) fail("${problems.size} problem(s) at $width:\n" + problems.joinToString("\n"))
    }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class CardRender2215At360UiTest : CardRender2215Base("360dp")

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class CardRender2215At411UiTest : CardRender2215Base("411dp")

/** 2.3.0 (card hd230-card-rendering): every captured card also draws whole on the narrowest phone and on a tablet. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h640dp")
class CardRender2215At320UiTest : CardRender2215Base("320dp")

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1280dp")
class CardRender2215At800UiTest : CardRender2215Base("800dp")
