package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppScreens
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.CardMatrix2215
import com.billmongan.herdrdroid.herdr.KindDollars
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.UseDollars
import com.billmongan.herdrdroid.herdr.amountText
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 2.3.7 (Bill, 2026-12-26: a price in Usage was squeezed into a sliver, letters under each other, and
 * no test saw it): the shared narrow-and-large-text fit checker of [NarrowLargeFit237] driven over real
 * screens and cards.
 *
 * Every top level [Screen] and every card kind of [CardMatrix2215] is drawn at 320 dp with font scale 1.3
 * and 2.0 and run through the checker; what each draw produces goes to
 * build/test-results/testDebugUnitTest/narrow-large-237-*.tsv. The old `AgentUseLine` row, copied here as
 * a private composable, must fail the checker (rules a and b). The unit cases pin the checker's rules: a
 * word that breaks while it would fit, a normal wrap between two words that must stay quiet, a plain
 * clickable ancestor that is not an "open whole" control, touch bounds that cross the window edge, and
 * three controls that share one long label.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NarrowLarge237UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val scales = listOf(1.3f to "1.3", 2.0f to "2.0")

    /** One row of a table: its label, the font scale, the scale's name and what to draw. */
    private data class Case<T>(val label: String, val scale: Float, val scaleName: String, val value: T)

    /** The made-up usage numbers: a 10-digit count and a price, as the brief asks. */
    private fun dollars(total: Double) =
        UseDollars(total, KindDollars(0.0, 0.0, 0.0, 0.0), estimated = true, known = true, missing = false, unpriced = emptyList())

    private fun summary(count: Long) =
        AgentUseSummary(count, 9_876_543_210, dollars(12_345.67), counting = false, read = true)

    private fun root(): SemanticsNode = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode()

    private fun faults(label: String) = NarrowLargeFit237.check(root(), label, rule.density.density)

    private fun write(name: String, rows: List<String>) {
        File("build/test-results/testDebugUnitTest").apply { mkdirs() }.resolve(name).writeText(rows.joinToString("\n") + "\n")
    }

    /** The old `AgentUseLine` row (before origin/main's b6675da82): a Row of two 12.sp Texts, no weight. */
    @Composable
    private fun OldAgentRow(s: AgentUseSummary) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tokens today " + amountText(s.today.toDouble(), LimitUnit.TOKENS) +
                    " · 7 days " + amountText(s.week.toDouble(), LimitUnit.TOKENS),
                color = Palette.Muted, fontSize = 12.sp,
            )
            Text(
                " · " + amountText(s.dollars!!.total, LimitUnit.DOLLARS) +
                    if (s.dollars!!.estimated) " estimated" else "",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }
    }

    /** Item 5: the row that caused the fault breaks inside words that would fit the parent. */
    @Test fun theOldAgentRowFailsTheChecker() {
        rule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Column {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                        OldAgentRow(summary(1_234_567_890))
                    }
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2.0f)) {
                        OldAgentRow(summary(1_234_567_890))
                    }
                }
            }
        }
        rule.waitForIdle()
        val got = faults("old-agent-row")
        assertTrue("rule a missing: $got", got.any { it.rule == "a" })
        assertTrue("rule b missing: $got", got.any { it.rule == "b" })
    }

    /**
     * Rule (a) must stay quiet on a normal wrap between two words: the two words together with the space
     * are wider than the parent, although each word on its own would fit. The old guard read the widest
     * word of the whole text and called this a break inside a word.
     */
    @Test fun aWrapBetweenTwoWordsIsNotABreakInsideAWord() {
        rule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Box(Modifier.width(300.dp)) {
                    Text("a".repeat(23) + " " + "b".repeat(23), color = Palette.Ink, fontSize = 12.sp)
                }
            }
        }
        rule.waitForIdle()
        val got = faults("wrap-between-words")
        assertTrue("rule a fired on a word wrap: $got", got.none { it.rule == "a" })
    }

    /** Rule (a) still bites the fault it was written for: a word squeezed under a narrower box. */
    @Test fun aWordWiderThanItsBoxIsReported() {
        rule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Box(Modifier.width(100.dp)) {
                    Text("m".repeat(25), color = Palette.Ink, fontSize = 12.sp)
                }
            }
        }
        rule.waitForIdle()
        val got = faults("word-under-box")
        assertTrue("rule a missing: $got", got.any { it.rule == "a" })
    }

    /** H3: a plain clickable card is not an "open the whole thing" control, so cut text is still a fault. */
    @Test fun aPlainClickableAncestorDoesNotOpenTheWholeText() {
        val cut = "A very long line of text that cannot fit on one line and is clipped without any ellipsis at all"
        rule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Column {
                    for ((scale, _) in scales) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                            Box(Modifier.fillMaxWidth().clickable { }.semantics { contentDescription = "card" }) {
                                Text(cut, color = Palette.Ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Clip)
                            }
                            Box(Modifier.fillMaxWidth().clickable { }.semantics { contentDescription = "Show raw" }) {
                                Text(cut, color = Palette.Ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Clip)
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val got = faults("cut-under-clickable")
        // Two plain cards (one per scale) are cut; the two "Show raw" cards open the whole of the text.
        val cutFaults = got.count { it.rule == "d" }
        assertTrue("expected 2 cut faults (plain cards), got $cutFaults: $got", cutFaults == 2)
    }

    /** M2: the touch target, not the layout box, is what a finger reaches; past the window is a fault. */
    @Test fun touchBoundsPastTheWindowAreReported() {
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(200.dp)) {
                Box(
                    Modifier.align(Alignment.CenterEnd).width(10.dp).height(48.dp)
                        .clickable { }.semantics { contentDescription = "edge" },
                ) {}
            }
        }
        rule.waitForIdle()
        val got = faults("touch-off-window")
        val off = got.filter { it.rule == "c" && "outside the window" in it.detail }
        assertTrue("no off-window fault: $got", off.isNotEmpty())
    }

    /** L1: three controls that share one long label are still told apart by their ids. */
    @Test fun controlsThatShareALongLabelAreNamedApart() {
        val label = "the same rather long label for three different controls"
        rule.setContent {
            Box(Modifier.fillMaxWidth().height(200.dp)) {
                repeat(3) {
                    Box(
                        Modifier.align(Alignment.TopStart).width(100.dp).height(60.dp)
                            .clickable { }.semantics { contentDescription = label },
                    ) {}
                }
            }
        }
        rule.waitForIdle()
        val got = faults("same-label")
        val overlaps = got.filter { it.rule == "c" && "overlaps" in it.detail }
        assertTrue("overlaps: $got", overlaps.size == 3)
        assertTrue("names collide: ${overlaps.map { it.detail }}", overlaps.map { it.detail }.distinct().size == 3)
    }

    /** Item 4, cards: every card kind at 320 dp with the two large font scales. */
    @Test fun everyCardKindAt320DpAndLargeText() {
        val cards = runBlocking {
            CardMatrix2215.sources().mapNotNull { s ->
                CardMatrix2215.card(s)?.takeIf { !it.terminalReview && it.choices.isNotEmpty() }?.let { s to it }
            }
        }.distinctBy { (_, p) -> p }
        assertTrue("cards: ${cards.size}", cards.size >= 300)
        val kinds = LinkedHashSet<String>()
        val cases = mutableListOf<Case<Pair<String, Prompt>>>()
        for ((s, p) in cards) {
            val kind = CardMatrix2215.kind(p)
            if (!kinds.add(kind)) continue
            for ((scale, name) in scales) cases += Case("card:$kind@$name", scale, name, s.agent to p)
        }
        assertTrue("kinds: ${kinds.size}", kinds.size >= 10)
        var index by mutableStateOf(0)
        rule.setContent {
            val c = cases[index]
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    val (agent, p) = c.value
                    PromptQuestion(p, agent = agent, screen = null)
                    PromptCard(
                        p = p, agent = agent, onChoice = {}, onKey = {}, onTypeAnswer = {},
                        autoExpand = true, onTypedChoice = {}, onShowTerminal = {},
                    )
                }
            }
        }
        val rows = mutableListOf("case\tstatus\tdetail")
        for (i in cases.indices) {
            rule.runOnUiThread { index = i }
            rule.waitForIdle()
            val got = faults(cases[i].label)
            rows += listOf(cases[i].label, if (got.isEmpty()) "OK" else "FAULT", got.joinToString(" | ").take(200)).joinToString("\t")
        }
        write("narrow-large-237-cards.tsv", rows)
        assertTrue("every case drawn", rows.size - 1 == cases.size)
    }

    /** Item 4, screens: every top level screen at 320 dp with the two large font scales. */
    @Test fun everyTopLevelScreenAt320DpAndLargeText() {
        val rig = AskRig()
        try {
            for (s in listOf(rig.a, rig.b)) s.plugins.listWorks = true
            val screens = listOf(
                "Servers" to Screen.Servers,
                "EditServer" to Screen.EditServer(null),
                "Tabs" to Screen.Tabs,
                "Home" to Screen.Home,
                "Agent" to Screen.Agent(rig.a.pane().id),
                "Settings" to Screen.Settings(Screen.Home),
                "Part" to Screen.Part(SettingsPart.entries.first(), Screen.Home),
                "Plugins" to Screen.Plugins(Screen.Home),
                "Files" to Screen.Files("/work/demo", Screen.Agent(rig.a.pane().id)),
                "Away" to Screen.Away(Screen.Agent(rig.a.pane().id)),
                "Work" to Screen.Work(rig.a.pane().id),
                "Changes" to Screen.Changes(rig.a.pane().id),
                "Challenge" to Screen.Challenge(rig.a.pane().id),
                "AskTwo" to Screen.AskTwo,
                "Search" to Screen.Search,
                "SearchAll" to Screen.SearchAll,
                "Usage" to Screen.Usage,
                "History" to Screen.History(rig.a.pane().id),
                "Questions" to Screen.Questions,
                "Board" to Screen.Board,
                "Cogload" to Screen.Cogload,
                "ParserSelfCheck" to Screen.ParserSelfCheck(Screen.Settings(Screen.Home)),
                "Bench" to Screen.Bench(Screen.Settings(Screen.Home)),
                "WhatsNew" to Screen.WhatsNew,
            )
            assertTrue("screens: ${screens.size}", screens.size == 24)
            val cases = screens.flatMap { (label, s) ->
                scales.map { (scale, name) -> Case("screen:$label@$name", scale, name, s) }
            }
            var index by mutableStateOf(0)
            rule.setContent {
                val c = cases[index]
                CompositionLocalProvider(
                    LocalDensity provides Density(rule.density.density, c.scale),
                    LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {}),
                ) { AppScreens(rig.vm) }
            }
            val rows = mutableListOf("case\tstatus\tdetail")
            for (i in cases.indices) {
                val screen = cases[i].value
                rule.runOnUiThread { index = i; rig.vm.screen = screen }
                rule.waitForIdle()
                val got = try {
                    faults(cases[i].label)
                } catch (t: Throwable) {
                    listOf(NarrowLargeFit237.Fault(cases[i].label, "render", t.javaClass.simpleName + ": " + t.message))
                }
                rows += listOf(cases[i].label, if (got.isEmpty()) "OK" else "FAULT", got.joinToString(" | ").take(200)).joinToString("\t")
            }
            write("narrow-large-237-screens.tsv", rows)
            assertTrue("every case drawn", rows.size - 1 == cases.size)
        } finally {
            rule.runOnUiThread { rig.close() }
        }
    }
}
