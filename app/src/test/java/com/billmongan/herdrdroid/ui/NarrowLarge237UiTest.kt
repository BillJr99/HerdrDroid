package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppScreens
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.board.buildReleasePlan
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.AgentUseRow
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.CardMatrix2215
import com.billmongan.herdrdroid.herdr.KindDollars
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UseDollars
import com.billmongan.herdrdroid.herdr.amountText
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.util.ArrayDeque

/** The made-up long values every screen and card is drawn with, so a fit fault has room to show. */
private const val LONG_AGENT = "fixture-agent-with-a-very-long-display-name"
private const val LONG_SERVER = "fixture-server-with-a-very-long-name"
private const val LONG_FOLDER = "/work/a-very-long-fixture-folder-name"
private const val LONG_MODEL = "fixture-model-with-a-very-long-name-2026"
private const val LONG_COUNT = 1_234_567_890L
private const val LONG_PRICE = 12_345.67
private val LONG_QUESTION = "A very long made-up question about $LONG_MODEL on $LONG_SERVER in $LONG_FOLDER, " +
    "with a 10-digit count $LONG_COUNT and a price $LONG_PRICE dollars, asking whether to go on"
private val LONG_COMMAND =
    "cd $LONG_FOLDER && herdr --model $LONG_MODEL run --count $LONG_COUNT --price $LONG_PRICE --server $LONG_SERVER"

/**
 * 2.3.7 (the user, 2026-12-26: a price in Usage was squeezed into a sliver, letters under each other, and
 * no test saw it): the shared narrow-and-large-text fit checker of [NarrowLargeFit237] driven over real
 * screens and cards.
 *
 * Every top level [Screen] and every card kind of [CardMatrix2215] is drawn at 320 dp with font scale 1.3
 * and 2.0 and run through the checker; what each draw produces goes to
 * build/test-results/testDebugUnitTest/narrow-large-237-*.tsv. A fault that is not in
 * app/src/test/resources/narrow-large-237-known.txt fails the test, and a line of that file that the run no
 * longer finds fails too, so the list only shrinks. The old `AgentUseLine` row, copied here as a private
 * composable, must fail the checker (rules a and b). The unit cases pin the checker's rules: a word that
 * breaks while it would fit, a normal wrap between two words that must stay quiet, a plain clickable
 * ancestor that is not an "open whole" control, touch bounds that cross the window edge, three controls
 * that share one long label, and a card that is taller at font scale 2.0 than at 1.3.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NarrowLarge237UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val scales = listOf(1.3f to "1.3", 2.0f to "2.0")

    /** One row of a table: its label, the font scale and what to draw. */
    private data class Case<T>(val label: String, val scale: Float, val value: T)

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

    /** The stable part of a fault: its case, rule and control, with no pixel number or node id. */
    private fun key(f: NarrowLargeFit237.Fault): String {
        val control = when (f.rule) {
            "c" -> if (" overlaps " in f.detail) f.detail.substringBefore(" by ")
            else f.detail.substringBefore(" lies ").substringBefore(" is ")
            else -> f.detail.substringAfter('"').substringBefore('"')
        }
        val name = control.replace(Regex(" ?#\\d+"), "")
        val version = com.billmongan.herdrdroid.BuildConfig.VERSION_NAME
        val stable = when (name) {
            version -> "VERSION"
            "HerdrDroid $version" -> "HerdrDroid VERSION"
            else -> name
        }
        return f.screen + "\t" + f.rule + "\t" + stable
    }

    /**
     * Every fault of a table must be one line of narrow-large-237-known.txt, and every line of that
     * table's half of the file must still be found: a new squeeze fails here, and a fixed one says
     * "remove the line". The file holds both tables, so each test reads the lines whose case starts
     * with its own name ("card:" or "screen:").
     */
    private fun checkKnown(table: String, found: List<NarrowLargeFit237.Fault>) {
        val resource = checkNotNull(javaClass.getResource("/narrow-large-237-known.txt")) {
            "narrow-large-237-known.txt is missing from the test resources"
        }
        val expected = File(resource.toURI()).readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .filter { it.substringBefore('\t').startsWith(table + ":") }.toSet()
        val got = found.map { key(it) }.toSet()
        val unknown = got - expected
        val fixed = expected - got
        assertTrue("$table: faults not in narrow-large-237-known.txt: $unknown", unknown.isEmpty())
        assertTrue("$table: lines no longer found, remove them: $fixed", fixed.isEmpty())
    }

    /** The height the first text of the drawn card took, so a font scale that was never applied cannot pass. */
    private fun firstTextHeight(): Float {
        val stack = ArrayDeque<SemanticsNode>()
        stack += root()
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            if (get != null) {
                val results = mutableListOf<TextLayoutResult>()
                get(results)
                val r = results.firstOrNull()
                if (r != null && r.layoutInput.text.text.isNotBlank()) return n.boundsInRoot.height
            }
            for (i in n.children.indices.reversed()) stack += n.children[i]
        }
        return 0f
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

    /** One card kind at one font scale, with the long made-up values of the brief. */
    @Composable
    private fun OneCard(c: Case<Pair<String, Prompt>>) {
        val p = c.value.second.copy(question = LONG_QUESTION, preview = LONG_COMMAND)
        Box(Modifier.width(320.dp).fillMaxHeight()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                PromptQuestion(p, agent = LONG_AGENT, screen = null)
                PromptCard(
                    p = p, agent = LONG_AGENT, onChoice = {}, onKey = {}, onTypeAnswer = {},
                    autoExpand = true, onTypedChoice = {}, onShowTerminal = {},
                )
            }
        }
    }

    /** Every card kind of the matrix, once at each font scale. */
    private fun cardCases(): List<Case<Pair<String, Prompt>>> {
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
            for ((scale, name) in scales) cases += Case("card:$kind@$name", scale, s.agent to p)
        }
        assertTrue("kinds: ${kinds.size}", kinds.size >= 10)
        return cases
    }

    /** The open server's fixtures carry the brief's long names and numbers, so the screens show them. */
    private fun longRig(): AskRig {
        val rig = AskRig(AskSide(LONG_SERVER), AskSide(LONG_SERVER + "-watched"))
        for (s in listOf(rig.a, rig.b)) s.plugins.listWorks = true
        rig.state(
            "panes", listOf(
                Pane("p1", "tab", "w1", LONG_AGENT, Status.IDLE, "", LONG_FOLDER, tabLabel = "worker", scrollOffset = 0,
                    terminalId = "t-${rig.a.server.id}"),
            ),
        )
        rig.vm.agentUse.took(
            rig.a.server.id, "$LONG_AGENT|$LONG_FOLDER",
            AgentUse(
                LONG_AGENT,
                listOf(AgentUseRow(LocalDate.now().toString(), LONG_MODEL, LONG_COUNT, 0, 0, 0, LONG_PRICE, 1)),
                complete = true,
            ),
        )
        return rig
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

    @Test fun trailingSpacesAreNotMissingText() {
        rule.setContent { Text("Agent · ", maxLines = 1) }
        rule.waitForIdle()
        val got = faults("trailing-space")
        assertTrue("reported a missing space as cut text: $got", got.none { it.rule == "d" })
    }

    @Test fun onlyVersionLabelsChangeInFaultKeys() {
        val version = com.billmongan.herdrdroid.BuildConfig.VERSION_NAME
        fun label(text: String) = key(NarrowLargeFit237.Fault("sample", "a", "\"$text\"")).substringAfterLast('\t')
        assertTrue(label(version) == "VERSION")
        assertTrue(label("HerdrDroid $version") == "HerdrDroid VERSION")
        assertTrue(label("Cost 2.50") == "Cost 2.50")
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

    /**
     * Rule (d) counts a sideways scroll as a way to read the whole line, which is how the app shows a
     * one-line command or path: it is cut on purpose and the box scrolls. The plain-clickable case
     * above still fails, so relaxing this does not switch rule (d) off.
     */
    @Test fun aSidewaysScrollOpensTheWholeLine() {
        rule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Column {
                    for ((scale, _) in scales) {
                        CompositionLocalProvider(LocalDensity provides Density(rule.density.density, scale)) {
                            Text(
                                LONG_COMMAND, fontFamily = Fonts.Mono, fontSize = 13.sp, softWrap = false,
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val got = faults("scroll-opens")
        assertTrue("rule d fired on a sideways scroll: $got", got.none { it.rule == "d" })
    }

    @Test fun expandedAndPartlyScrolledTargetsHaveTheirFullTouchHeight() {
        rule.setContent {
            Column(Modifier.width(320.dp).height(80.dp).verticalScroll(rememberScrollState())) {
                Box(Modifier.padding(8.dp).width(80.dp).height(40.dp).clickable { })
                Box(Modifier.width(80.dp).height(40.dp).clickable { })
            }
        }
        rule.waitForIdle()
        val got = faults("expanded-and-scrolled")
        assertTrue("reported a full touch target as short: $got", got.none { it.rule == "c" })
    }

    @Test fun aRealShortTouchTargetStillFails() {
        rule.setContent {
            val view = LocalViewConfiguration.current
            val small = object : ViewConfiguration by view {
                override val minimumTouchTargetSize = DpSize(32.dp, 32.dp)
            }
            CompositionLocalProvider(LocalViewConfiguration provides small) {
                Box(Modifier.width(120.dp).height(32.dp).clickable { })
            }
        }
        rule.waitForIdle()
        val got = faults("short-target")
        assertTrue("missed a short target: $got", got.any { it.rule == "c" && "under 48dp" in it.detail })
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

    /**
     * Rule (c) reads height from the touch bounds, which are empty for a target an ancestor clipped
     * away: its own size is real, so it is not called short. A target that is itself zero high has
     * neither touch bounds nor a height and still fails. Neither box has a scroll parent.
     */
    @Test fun aClippedAwayTargetIsNotShortAndAZeroHeightOneStillIs() {
        rule.setContent {
            Box(Modifier.width(320.dp).fillMaxHeight()) {
                Column {
                    // Reports no height of its own, but measures the child as if it had room: this is a
                    // target an ancestor clipped away, whose own size is real and whose touch bounds are
                    // empty. (requiredHeight would constrain the child to 0 too, which is the other case.)
                    Box(Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                        layout(placeable.width, 0) { placeable.place(0, 0) }
                    }) {
                        Box(
                            Modifier.fillMaxWidth().height(60.dp)
                                .clickable { }.semantics { contentDescription = "clipped-away" },
                        ) {}
                    }
                    Box(
                        Modifier.fillMaxWidth().height(0.dp)
                            .clickable { }.semantics { contentDescription = "zero-height" },
                    ) {}
                }
            }
        }
        rule.waitForIdle()
        val got = faults("clip-and-zero")
        val heights = got.filter { it.rule == "c" && " under 48dp" in it.detail }
        assertTrue("clipped-away target reported as short: $heights", heights.none { "clipped-away" in it.detail })
        assertTrue("zero-height target not reported: $heights", heights.any { "zero-height" in it.detail })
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

    /** H1: the card table really draws each card at its font scale; a forgotten LocalDensity would draw both at 1.0. */
    @Test fun aCardIsTallerAtFontScaleTwoThanAtOnePointThree() {
        val cases = cardCases()
        val one = cases.first().value
        var index by mutableStateOf(0)
        rule.setContent {
            val c = cases[index]
            CompositionLocalProvider(LocalDensity provides Density(rule.density.density, c.scale)) { OneCard(c) }
        }
        val low = cases.indexOfFirst { it.value == one && it.scale == 1.3f }
        val high = cases.indexOfFirst { it.value == one && it.scale == 2.0f }
        rule.runOnUiThread { index = low }
        rule.waitForIdle()
        val atOnePointThree = firstTextHeight()
        rule.runOnUiThread { index = high }
        rule.waitForIdle()
        val atTwo = firstTextHeight()
        assertTrue("the card is not taller at 2.0 ($atTwo) than at 1.3 ($atOnePointThree)", atTwo > atOnePointThree)
    }

    /** Item 4, cards: every card kind at 320 dp with the two large font scales. */
    @Test fun everyCardKindAt320DpAndLargeText() {
        val cases = cardCases()
        var index by mutableStateOf(0)
        rule.setContent {
            val c = cases[index]
            CompositionLocalProvider(LocalDensity provides Density(rule.density.density, c.scale)) { OneCard(c) }
        }
        val rows = mutableListOf("case\tstatus\tdetail")
        val found = mutableListOf<NarrowLargeFit237.Fault>()
        for (i in cases.indices) {
            rule.runOnUiThread { index = i }
            rule.waitForIdle()
            val got = faults(cases[i].label)
            found += got
            rows += listOf(cases[i].label, if (got.isEmpty()) "OK" else "FAULT", got.joinToString(" | ")).joinToString("\t")
        }
        write("narrow-large-237-cards.tsv", rows)
        checkKnown("card", found)
        assertTrue("every case drawn", rows.size - 1 == cases.size)
    }

    @Test fun aPartlyVisibleDrawerStillReportsUnreachableButtons() {
        rule.setContent {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.offset(x = (-60).dp).width(120.dp).testTag("session-drawer")) {
                    Box(Modifier.width(48.dp).height(48.dp).clickable { })
                }
            }
        }
        rule.waitForIdle()
        val got = faults("partly-open")
        assertTrue("missed the button outside the window: $got",
            got.any { it.rule == "c" && "outside the window" in it.detail })
    }

    @Test fun openDrawerControlsAreNamedAndReachable() {
        val rig = longRig()
        try {
            var scale by mutableStateOf(1.3f)
            rule.setContent {
                CompositionLocalProvider(LocalDensity provides Density(rule.density.density, scale)) {
                    SessionDrawer(rig.vm)
                }
            }
            for ((font, name) in scales) {
                rule.runOnUiThread { scale = font }
                rule.waitForIdle()
                for (label in listOf("New session", "New task", "Search sessions")) {
                    val node = rule.onNodeWithContentDescription(label).fetchSemanticsNode()
                    val touch = node.touchBoundsInRoot
                    assertTrue("$label at $name: $touch", touch.height >= 48 * rule.density.density &&
                        touch.left >= -1 && touch.right <= root().size.width + 1)
                }
                val got = faults("drawer@$name")
                assertTrue("drawer controls: $got", got.none { it.rule == "c" })
            }
        } finally {
            rule.runOnUiThread { rig.close() }
        }
    }

    /** Item 4, screens: every top level screen and every settings page at 320 dp with the two large font scales. */
    @Test fun everyTopLevelScreenAt320DpAndLargeText() {
        val rig = longRig()
        try {
            val screens = listOf(
                "Servers" to Screen.Servers,
                "EditServer" to Screen.EditServer(null),
                "Tabs" to Screen.Tabs,
                "Home" to Screen.Home,
                "Agent" to Screen.Agent(rig.a.pane().id),
                "Settings" to Screen.Settings(Screen.Home),
                "Plugins" to Screen.Plugins(Screen.Home),
                "Loop" to Screen.Plugin(AppPlugin.LOOP.key, null, Screen.Home),
                "Files" to Screen.Files(LONG_FOLDER, Screen.Agent(rig.a.pane().id)),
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
                "ReleaseDashboard" to Screen.ReleaseDashboard,
                "Cogload" to Screen.Cogload,
                "ParserSelfCheck" to Screen.ParserSelfCheck(Screen.Settings(Screen.Home)),
                "Bench" to Screen.Bench(Screen.Settings(Screen.Home)),
                "WhatsNew" to Screen.WhatsNew,
            ) + SettingsPart.entries.map { "Part:${it.name}" to Screen.Part(it, Screen.Home) }
            assertTrue("screens: ${screens.size}", screens.size == 25 + SettingsPart.entries.size)
            val cases = screens.flatMap { (label, s) ->
                scales.map { (scale, name) -> Case("screen:$label@$name", scale, s) }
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
            val found = mutableListOf<NarrowLargeFit237.Fault>()
            for (i in cases.indices) {
                val screen = cases[i].value
                rule.runOnUiThread { index = i; rig.vm.screen = screen }
                rule.waitForIdle()
                val got = faults(cases[i].label)
                found += got
                rows += listOf(cases[i].label, if (got.isEmpty()) "OK" else "FAULT", got.joinToString(" | ")).joinToString("\t")
            }
            write("narrow-large-237-screens.tsv", rows)
            checkKnown("screen", found)
            assertTrue("every case drawn", rows.size - 1 == cases.size)
        } finally {
            rule.runOnUiThread { rig.close() }
        }
    }

    /** hd237-needs-you: Waiting on you populated across two servers at 320 dp with 1.3x and 2.0x text. */
    @Test fun waitingOnYouPopulatedTwoServersFitsAt320DpAndLargeText() {
        val rig = longRig()
        try {
            rig.a.ask("Q-nl1", command = "touch alpha-check.txt", age = 300, tab = "tab", summary = "Checks first server.")
            rig.b.ask("Q-nl2", command = "touch beta-check.txt", age = 60, tab = "tab", summary = "Checks second server.")
            rig.read()
            val cases = scales.map { (scale, name) -> Case("screen:QuestionsPopulated@$name", scale, Unit) }
            var index by mutableStateOf(0)
            rule.setContent {
                val c = cases[index]
                CompositionLocalProvider(
                    LocalDensity provides Density(rule.density.density, c.scale),
                    LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {}),
                ) { QuestionsScreen(rig.vm) }
            }
            val found = mutableListOf<NarrowLargeFit237.Fault>()
            for (i in cases.indices) {
                rule.runOnUiThread { index = i }
                rule.waitForIdle()
                val r = root()
                val viewportBottom = r.size.height.toFloat()
                // A control straddling or below the LazyColumn bottom edge has clipped touchBoundsInRoot;
                // verify its unclipped layout height directly and check every other control with NarrowLargeFit237.
                val clippedNames = buildSet {
                    val stack = ArrayDeque<SemanticsNode>()
                    stack += r
                    while (stack.isNotEmpty()) {
                        val n = stack.removeLast()
                        if (n.config.getOrNull(SemanticsActions.OnClick) != null &&
                            n.touchBoundsInRoot.height < n.size.height - 1f &&
                            (n.touchBoundsInRoot.bottom >= viewportBottom - 2f || n.touchBoundsInRoot.height <= 1f)
                        ) {
                            val hDp = n.size.height / rule.density.density
                            assertTrue("scroll-clipped control layout height under 48dp ($hDp dp)", hDp >= 48f)
                            n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.let { add(it.take(40)) }
                            n.config.getOrNull(SemanticsProperties.TestTag)?.let { add(it) }
                        }
                        for (j in n.children.indices.reversed()) stack += n.children[j]
                    }
                }
                found += faults(cases[i].label).filterNot { f ->
                    f.rule == "c" && ("(0px)" in f.detail || clippedNames.any { it.isNotEmpty() && it in f.detail })
                }
            }
            assertTrue("populated QuestionsScreen faults at 320 dp: $found", found.isEmpty())
        } finally {
            rule.runOnUiThread { rig.close() }
        }
    }

    /** hd237-release-page: the release page at 320 dp with the two large font scales and long names. */
    @Test fun releasePageAt320DpAndLargeText() {
        val cards = mapOf(
            "a" to BoardCard(JSONObject().put("id", "a").put("title", "[2.3.7] $LONG_QUESTION")
                .put("status", "blocked").put("owner", LONG_AGENT)
                .put("waiting_on", JSONArray(listOf("b")))),
            "b" to BoardCard(JSONObject().put("id", "b").put("title", "[2.3.7] $LONG_FOLDER")
                .put("status", "doing").put("owner", LONG_AGENT)),
            "c" to BoardCard(JSONObject().put("id", "c").put("title", "[2.3.7] $LONG_SERVER")
                .put("status", "done").put("owner", LONG_AGENT)),
        )
        val plan = buildReleasePlan("2.3.7",
            mapOf(LONG_SERVER to BoardServer("store", cards = cards))) { _, _ -> false }
        val found = mutableListOf<NarrowLargeFit237.Fault>()
        val rows = mutableListOf("case\tstatus\tdetail")
        var index by mutableStateOf(0)
        rule.setContent {
            val (scale, _) = scales[index]
            CompositionLocalProvider(LocalDensity provides Density(rule.density.density, scale)) {
                Box(Modifier.width(320.dp).fillMaxHeight()) {
                    ReleaseScreen(releases = listOf("2.3.7"), selected = "2.3.7",
                        onSelect = {}, plan = plan, age = "Updated now", onRefresh = {},
                        onOpen = { _, _ -> }, onBack = {})
                }
            }
        }
        for ((_, name) in scales) {
            rule.runOnUiThread { index = scales.indexOfFirst { it.second == name } }
            rule.waitForIdle()
            val got = faults("release:$name")
            found += got
            rows += listOf("release:$name", if (got.isEmpty()) "OK" else "FAULT", got.joinToString(" | ")).joinToString("\t")
        }
        write("narrow-large-237-release.tsv", rows)
        checkKnown("release", found)
    }
}
