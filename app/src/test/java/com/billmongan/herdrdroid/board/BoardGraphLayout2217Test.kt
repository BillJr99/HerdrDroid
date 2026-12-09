package com.billmongan.herdrdroid.board

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardGraphLayout2217Test {
    private val metrics = BoardTextMetrics { it.length * 7f }
    private val config = BoardGraphConfig(padX = 10f, padY = 8f, lineHeight = 16f, maxTextWidth = 150f, layerGap = 40f, rowGap = 12f, margin = 10f)

    private fun card(id: String, title: String = id, status: String = "doing", owner: String = "", deps: List<String> = emptyList(), waiting: List<String> = emptyList()) =
        BoardCard(JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
            .put("depends_on", JSONArray(deps)).put("waiting_on", JSONArray(waiting)))

    private fun layout(cards: List<BoardCard>) = layoutBoardGraph(cards, metrics, config)

    @Test fun chainGetsOneColumnPerStep() {
        val g = layout(listOf(card("c", deps = listOf("b")), card("b", deps = listOf("a")), card("a")))
        assertEquals(listOf(0, 1, 2), listOf("a", "b", "c").map { g.node(it)!!.layer })
        assertTrue(g.node("a")!!.x < g.node("b")!!.x && g.node("b")!!.x < g.node("c")!!.x)
    }

    @Test fun diamondUsesLongestPath() {
        val g = layout(listOf(card("d", deps = listOf("b", "c", "a")), card("b", deps = listOf("a")), card("c", deps = listOf("a")), card("a")))
        assertEquals(listOf(0, 1, 1, 2), listOf("a", "b", "c", "d").map { g.node(it)!!.layer })
    }

    @Test fun fanInAndFanOut() {
        val out = layout(listOf(card("r"), card("x", deps = listOf("r")), card("y", deps = listOf("r")), card("z", deps = listOf("r"))))
        assertEquals(listOf(0, 1, 1, 1), listOf("r", "x", "y", "z").map { out.node(it)!!.layer })
        val into = layout(listOf(card("s"), card("t"), card("u"), card("w", deps = listOf("s", "t", "u"))))
        assertEquals(1, into.node("w")!!.layer)
        assertEquals(3, into.edges.count { it.toId == "w" })
    }

    @Test fun cyclesTerminateAreBrokenAndMarked() {
        val g = layout(listOf(card("a", deps = listOf("c")), card("b", deps = listOf("a")), card("c", deps = listOf("b")), card("self", deps = listOf("self"))))
        assertEquals(4, g.nodes.size)
        assertTrue(g.edges.any { it.cyclic })
        assertTrue(g.edges.single { it.fromId == "self" }.cyclic)
        assertEquals(3, g.edges.filter { it.toId in setOf("a", "b", "c") }.size)
        // The acyclic part still layers sensibly: at most two live edges among a, b, c.
        assertEquals(2, g.edges.count { !it.cyclic && it.fromId != "self" })
        assertEquals(setOf(0, 1, 2), g.nodes.filter { it.id in setOf("a", "b", "c") }.map { it.layer }.toSet())
    }

    @Test fun edgesGoFromDependencyToDependentAndUseBothFields() {
        val g = layout(listOf(card("job", deps = listOf("x")), card("x"), card("w", waiting = listOf("x"))))
        assertEquals(setOf("x" to "job", "x" to "w"), g.edges.map { it.fromId to it.toId }.toSet())
        assertTrue(g.edges.none { it.cyclic })
    }

    @Test fun unknownDependencyBecomesTextInsideTheBoxNotAnEdge() {
        val g = layout(listOf(card("a", waiting = listOf("nightly-build"))))
        assertTrue(g.edges.isEmpty())
        assertTrue(g.node("a")!!.lines.any { it.contains("nightly-build") })
    }

    @Test fun nodesAreNeverSmallerThanTheirTextAndKeepFullIds() {
        val longId = "hd2217-board-graph-with-an-extremely-long-card-identifier-that-exceeds-the-preferred-width"
        val g = layout(listOf(card(longId, title = "A very long title that has to wrap over several lines to fit the preferred box width nicely")))
        val n = g.node(longId)!!
        assertEquals(longId, n.lines.first())
        assertTrue(n.width >= n.lines.maxOf { metrics.width(it) } + 2 * config.padX)
        assertTrue(n.height >= n.lines.size * config.lineHeight + 2 * config.padY)
        val titleLines = n.lines.drop(1).filter { !it.startsWith("Doing") && it != "doing" }
        assertTrue(titleLines.size <= 3)
        assertEquals("A very long title that has to wrap over several lines to fit the preferred box width nicely".split(" "), titleLines.joinToString(" ").split(" "))
    }

    @Test fun wordWiderThanTheLimitIsSplitNotDropped() {
        val lines = wrapBoardText("x ".repeat(2) + "w".repeat(60), 100f, metrics)
        assertEquals("xx" + "w".repeat(60), lines.joinToString("").replace(" ", ""))
        assertTrue(lines.all { metrics.width(it) <= 100f })
    }

    @Test fun nodesNeverOverlapOnTheRealisticBoard() {
        val g = layout(realisticBoard())
        assertEquals(25, g.nodes.size)
        for (i in g.nodes.indices) for (j in i + 1 until g.nodes.size) {
            val a = g.nodes[i]; val b = g.nodes[j]
            val apart = a.right <= b.x || b.right <= a.x || a.y + a.height <= b.y || b.y + b.height <= a.y
            assertTrue("${a.id} overlaps ${b.id}", apart)
        }
        g.nodes.forEach { assertTrue(it.x >= 0 && it.y >= 0 && it.right <= g.width && it.y + it.height <= g.height) }
        // Consistent spacing between columns.
        val cols = g.nodes.groupBy { it.layer }.toSortedMap()
        cols.entries.zipWithNext { a, b -> assertEquals(config.layerGap, b.value.minOf { it.x } - a.value.maxOf { it.right }, 0.01f) }
    }

    @Test fun realisticBoardEdgesConnectTheRightNodes() {
        val cards = realisticBoard()
        val g = layout(cards)
        val expected = cards.flatMap { c -> dependencyIds(c).filter { d -> cards.any { it.id == d } }.map { it to c.id } }.toSet()
        assertEquals(expected, g.edges.map { it.fromId to it.toId }.toSet())
        assertTrue(g.edges.none { it.cyclic })
        g.edges.forEach { assertTrue(g.node(it.fromId)!!.layer < g.node(it.toId)!!.layer) }
    }

    @Test fun orderingReducesCrossingsForATwistedPair() {
        // b2 depends on a2 and b1 on a1; a plain id order would cross, the barycenter pass untwists.
        val g = layout(listOf(card("a1"), card("a2"), card("b1", deps = listOf("a2")), card("b2", deps = listOf("a1"))))
        val ay = g.node("a1")!!.y < g.node("a2")!!.y
        val by = g.node("b2")!!.y < g.node("b1")!!.y
        assertEquals(ay, by)
    }

    @Test fun emptyBoardIsEmpty() = assertTrue(layout(emptyList()).nodes.isEmpty())

    @Test fun layoutIsDeterministic() {
        val a = layout(realisticBoard()); val b = layout(realisticBoard().reversed())
        assertEquals(a.nodes, b.nodes)
        assertEquals(a.routes, b.routes)
        assertFalse(a.nodes.isEmpty())
    }

    private fun segmentHitsBoxInterior(a: BoardGraphPoint, b: BoardGraphPoint, n: BoardGraphNode): Boolean {
        val pad = 0.5f
        val left = n.x + pad; val right = n.right - pad
        val top = n.y + pad; val bottom = n.y + n.height - pad
        if (left >= right || top >= bottom) return false
        val minX = minOf(a.x, b.x); val maxX = maxOf(a.x, b.x)
        val minY = minOf(a.y, b.y); val maxY = maxOf(a.y, b.y)
        return maxX > left && minX < right && maxY > top && minY < bottom
    }

    @Test fun selfLoopsBackEdgesAndSkipLayerEdgesRouteOutsideAllNodeBoxes() {
        val cards = listOf(
            card("a", deps = listOf("c")),
            card("b", deps = listOf("a")),
            card("c", deps = listOf("b", "a")),
            card("self", deps = listOf("self")),
        )
        val g = layout(cards)
        assertEquals(g.edges.size, g.routes.size)
        val back = g.routes.single { it.edge.fromId == "c" && it.edge.toId == "a" }
        val loop = g.routes.single { it.edge.fromId == "self" && it.edge.toId == "self" }
        val skip = g.routes.single { it.edge.fromId == "a" && it.edge.toId == "c" }
        listOf(back, loop, skip).forEach { r ->
            assertFalse("${r.edge} should use detour route", r.curved)
            assertTrue("${r.edge} should have multi-point detour", r.points.size >= 4)
            r.points.forEach { p ->
                assertTrue("${r.edge} point $p outside width ${g.width}", p.x in 0f..g.width)
                assertTrue("${r.edge} point $p outside height ${g.height}", p.y in 0f..g.height)
            }
            r.points.zipWithNext().forEach { (p0, p1) ->
                g.nodes.forEach { node ->
                    assertFalse("${r.edge} segment $p0->$p1 crosses ${node.id} interior", segmentHitsBoxInterior(p0, p1, node))
                }
            }
        }
    }

    @Test fun steepCurvedEdgeArrivesHorizontallyWhilePolylineKeepsLastSegmentDirection() {
        val fanOut = listOf(card("r")) + (1..6).map { card("c$it", deps = listOf("r")) }
        val fanGraph = layout(fanOut)
        val steep = fanGraph.routes.filter {
            it.edge.fromId == "r" &&
                kotlin.math.abs(it.points.last().y - it.points.first().y) > kotlin.math.abs(it.points.last().x - it.points.first().x)
        }
        assertTrue("Expected at least one steep curved edge in fan-out", steep.isNotEmpty())
        steep.forEach { r ->
            assertTrue("${r.edge} should be curved", r.curved)
            val c2 = r.curveControls().second
            assertEquals(r.points.last().y, c2.y, 0.001f)
            assertTrue(c2.x < r.points.last().x)
            val t = r.endTangent()
            assertTrue("${r.edge} tangent x should point right: $t", t.x > 0f)
            assertEquals(0f, t.y, 0.001f)
        }

        val selfLoop = layout(listOf(card("self", deps = listOf("self")))).routes.single()
        assertFalse(selfLoop.curved)
        val loopT = selfLoop.endTangent()
        assertEquals(0f, loopT.x, 0.001f)
        assertTrue("Self-loop should enter downward: $loopT", loopT.y > 0f)

        val cycle = layout(listOf(card("a", deps = listOf("c")), card("b", deps = listOf("a")), card("c", deps = listOf("b"))))
        val back = cycle.routes.single { it.edge.fromId == "c" && it.edge.toId == "a" }
        assertFalse(back.curved)
        val backT = back.endTangent()
        assertTrue("Back-edge should enter rightward: $backT", backT.x > 0f)
        assertEquals(0f, backT.y, 0.001f)

        val edge = BoardGraphEdge("x", "y", cyclic = false)
        assertEquals(
            BoardGraphPoint(0f, -20f),
            BoardGraphRoute(edge, listOf(BoardGraphPoint(0f, 30f), BoardGraphPoint(10f, 30f), BoardGraphPoint(10f, 10f)), curved = false).endTangent(),
        )
        assertEquals(
            BoardGraphPoint(-20f, 0f),
            BoardGraphRoute(edge, listOf(BoardGraphPoint(30f, 30f), BoardGraphPoint(30f, 10f), BoardGraphPoint(10f, 10f)), curved = false).endTangent(),
        )
    }

    /** About 25 cards shaped like a representative board listing: long ids, long titles, mixed statuses, fan-in, fan-out, a job label. */
    private fun realisticBoard(): List<BoardCard> {
        val s = listOf(
            card("hd2217-board-graph", "HerdrDroid 2.2.17: board dependency chart as horizontally scrolling mermaid-style graph", "doing", "claude"),
            card("hd2217-coordinator", "HerdrDroid 2.2.17 coordinator: land every branch, run full suite and publish", "waiting", "claude", deps = listOf("hd2217-board-graph", "hd2217-chat-drafts", "hd2217-usage-tiles", "hd2217-fleet-sort")),
            card("hd2217-chat-drafts", "Chat draft colour follow-up from the 2.2.16 review", "review", "agy"),
            card("hd2217-usage-tiles", "Usage tiles: show weekly pace line for every account", "doing", "omp"),
            card("hd2217-fleet-sort", "Fleet screen: stable sort for panes with equal status", "done", "pi"),
            card("hd2217-publish", "Publish HerdrDroid 2.2.17 signed APK from CI and verify the release assets", "waiting", "claude", deps = listOf("hd2217-coordinator"), waiting = listOf("nightly-ci-green")),
            card("hd2217-x-pull", "X pull of the repo after the 2.2.17 release push", "backlog", "claude", deps = listOf("hd2217-publish")),
            card("hd2217-readme", "README feature docs for the new board graph and fleet sort", "doing", "claude", deps = listOf("hd2217-board-graph", "hd2217-fleet-sort")),
            card("hd2217-leak-scan", "Leak scan of emails and surname variants across the diff", "waiting", "codex", deps = listOf("hd2217-readme", "hd2217-coordinator")),
            card("hd2217-lint-baseline", "Hold lint at the 29 error baseline with no new findings", "doing", "grok"),
            card("hd2217-dex-check", "DEX register check on the release APK", "waiting", "grok", deps = listOf("hd2217-coordinator", "hd2217-lint-baseline")),
            card("hd2216-board-followup", "Board detail: dependents and depends-on labels, follow-up from Bill's voice note", "done", "pi"),
            card("hd2216-cycle-banner", "Explain why a task is possibly circularly dependent on the card detail", "review", "agy", deps = listOf("hd2216-board-followup")),
            card("hd2216-wait-summary", "Waiting on N chip with one status count per target", "done", "omp", deps = listOf("hd2216-board-followup")),
            card("hd2217-card-actions", "Card actions: move, note and block from the detail screen", "doing", "opencode", deps = listOf("hd2216-cycle-banner", "hd2216-wait-summary")),
            card("hd2217-board-sync", "Board sync: resync when the rev jumps by more than one", "blocked", "claude", waiting = listOf("relay-quota-reset")),
            card("hd2217-ws-reconnect", "Websocket reconnect backoff for flaky Wi-Fi", "doing", "kiro"),
            card("hd2217-ws-tests", "Websocket reconnect tests with a fake clock", "waiting", "kiro", deps = listOf("hd2217-ws-reconnect")),
            card("hd2217-ws-docs", "Websocket reconnect docs", "backlog", "kiro", deps = listOf("hd2217-ws-reconnect", "hd2217-ws-tests")),
            card("hd2217-settings-theme", "Settings: persist dark palette variant across restarts", "review", "vibe"),
            card("hd2217-theme-shots", "Refresh screenshots for every palette variant", "waiting", "vibe", deps = listOf("hd2217-settings-theme", "hd2217-board-graph")),
            card("hd2217-asana-close", "Close linked Asana cards with verified notes", "backlog", "claude", deps = listOf("hd2217-publish", "hd2217-x-pull")),
            card("hd2217-vault-page", "Vault page for the 2.2.17 board graph design", "backlog", "claude", deps = listOf("hd2217-board-graph")),
            card("hd2217-retro", "Retrospective notes for the 2.2.17 cycle", "backlog", "claude", deps = listOf("hd2217-asana-close", "hd2217-vault-page")),
            card("hd2217-orphan", "Standalone cleanup of stale worktrees", "doing", "hermes"),
        )
        return s
    }
}
