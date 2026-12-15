package com.billmongan.herdrdroid.board

/**
 * 2.2.17 board dependency graph: a pure left-to-right layered layout (like a Mermaid flowchart LR).
 * Cards sit in columns by dependency depth (longest path), the order inside a column is tidied with
 * barycenter sweeps, and each box is sized from the measured width of its own text, so nothing is
 * ever cut off. No Android types here; the screen supplies the text measurer.
 */

/** Measures the width of one line of text, in the same unit as [BoardGraphConfig]. */
internal fun interface BoardTextMetrics {
    fun width(text: String): Float
}

/** Sizes and gaps, all in one unit (pixels in the app). */
internal data class BoardGraphConfig(
    val padX: Float,
    val padY: Float,
    val lineHeight: Float,
    /** Preferred widest text line of a title; wider only when a single word needs it. */
    val maxTextWidth: Float,
    val layerGap: Float,
    val rowGap: Float,
    val margin: Float,
    val maxTitleLines: Int = 3,
)

internal data class BoardGraphNode(
    val id: String,
    val status: String,
    /** The card id (never wrapped), then the wrapped title lines, then the status/owner line, then job lines. */
    val lines: List<String>,
    val layer: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = x + width
    val centerY: Float get() = y + height / 2f
}

/** An arrow from the card that is waited on ([fromId]) to the card that waits ([toId]). [cyclic] marks an edge broken to cut a cycle. */
internal data class BoardGraphEdge(val fromId: String, val toId: String, val cyclic: Boolean)

/** A point in [BoardGraph] canvas coordinates (same unit as [BoardGraphConfig]). */
internal data class BoardGraphPoint(val x: Float, val y: Float)

/** Routed geometry for one [edge]: either a smooth adjacent curve ([curved] = true) or an orthogonal detour around boxes. */
internal data class BoardGraphRoute(val edge: BoardGraphEdge, val points: List<BoardGraphPoint>, val curved: Boolean) {
    /** Control points (c1, c2) for a curved route's cubic Bezier from `points.first()` to `points.last()`. */
    fun curveControls(): Pair<BoardGraphPoint, BoardGraphPoint> {
        val start = points.first()
        val end = points.last()
        val dx = kotlin.math.abs(end.x - start.x).coerceAtLeast(40f) / 2f
        return BoardGraphPoint(start.x + dx, start.y) to BoardGraphPoint(end.x - dx, end.y)
    }

    /** Arrival direction vector at `points.last()`: cubic end tangent (`end - c2`) when curved, last segment when orthogonal. */
    fun endTangent(): BoardGraphPoint {
        if (points.size < 2) return BoardGraphPoint(0f, 0f)
        val end = points.last()
        val ref = if (curved) curveControls().second else points[points.size - 2]
        return BoardGraphPoint(end.x - ref.x, end.y - ref.y)
    }
}

internal data class BoardGraph(
    val nodes: List<BoardGraphNode>,
    val edges: List<BoardGraphEdge>,
    val width: Float,
    val height: Float,
    val routes: List<BoardGraphRoute> = emptyList(),
) {
    private val byId = nodes.associateBy { it.id }
    fun node(id: String): BoardGraphNode? = byId[id]
}

/** Greedy word wrap to [maxWidth]; a single word wider than that is split by characters. Never drops text. */
internal fun wrapBoardText(text: String, maxWidth: Float, metrics: BoardTextMetrics): List<String> {
    val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val lines = mutableListOf<String>()
    var current = ""
    fun place(piece: String) {
        val tryLine = if (current.isEmpty()) piece else "$current $piece"
        if (current.isEmpty() || metrics.width(tryLine) <= maxWidth) current = tryLine
        else { lines += current; current = piece }
    }
    for (word in words) {
        if (metrics.width(word) <= maxWidth) { place(word); continue }
        if (current.isNotEmpty()) { lines += current; current = "" }
        var chunk = ""
        for (ch in word) {
            if (chunk.isNotEmpty() && metrics.width(chunk + ch) > maxWidth) { lines += chunk; chunk = "" }
            chunk += ch
        }
        current = chunk
    }
    if (current.isNotEmpty()) lines += current
    return lines
}

/** Edges as (dependency -> dependent) among known cards, with cycle-closing edges marked. Never recurses. */
internal fun boardGraphEdges(cards: List<BoardCard>): List<BoardGraphEdge> {
    val ids = cards.map { it.id }.toSet()
    val out = linkedMapOf<String, MutableList<String>>()
    cards.forEach { out[it.id] = mutableListOf() }
    for (card in cards) for (dep in dependencyIds(card)) if (dep in ids) out.getValue(dep) += card.id
    val state = HashMap<String, Int>() // 1 on the DFS stack, 2 finished
    val cyclic = HashSet<Pair<String, String>>()
    for (start in out.keys) {
        if (state[start] != null) continue
        val stack = ArrayDeque<Pair<String, Iterator<String>>>()
        state[start] = 1
        stack.addLast(start to out.getValue(start).iterator())
        while (stack.isNotEmpty()) {
            val (node, it) = stack.last()
            if (it.hasNext()) {
                val next = it.next()
                when (state[next]) {
                    null -> { state[next] = 1; stack.addLast(next to out.getValue(next).iterator()) }
                    1 -> cyclic += node to next
                }
            } else { state[node] = 2; stack.removeLast() }
        }
    }
    return out.flatMap { (from, tos) -> tos.distinct().map { to -> BoardGraphEdge(from, to, (from to to) in cyclic) } }
}

/** Longest-path layer of every card over the edges that are not cyclic. */
internal fun boardGraphLayers(ids: List<String>, edges: List<BoardGraphEdge>): Map<String, Int> {
    val live = edges.filter { !it.cyclic }
    val indegree = ids.associateWith { 0 }.toMutableMap()
    live.forEach { indegree[it.toId] = indegree.getValue(it.toId) + 1 }
    val layer = ids.associateWith { 0 }.toMutableMap()
    val queue = ArrayDeque(ids.filter { indegree.getValue(it) == 0 })
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        for (edge in live) if (edge.fromId == id) {
            layer[edge.toId] = maxOf(layer.getValue(edge.toId), layer.getValue(id) + 1)
            indegree[edge.toId] = indegree.getValue(edge.toId) - 1
            if (indegree.getValue(edge.toId) == 0) queue.addLast(edge.toId)
        }
    }
    return layer
}

internal fun layoutBoardGraph(cards: List<BoardCard>, metrics: BoardTextMetrics, config: BoardGraphConfig, statusLabel: (String) -> String = { it }): BoardGraph {
    if (cards.isEmpty()) return BoardGraph(emptyList(), emptyList(), 0f, 0f)
    val sorted = cards.sortedBy { it.id }
    val byId = sorted.associateBy { it.id }
    val edges = boardGraphEdges(sorted)
    val layerOf = boardGraphLayers(sorted.map { it.id }, edges)

    // Order inside each column: id order, then barycenter sweeps down and up.
    val columns = (0..layerOf.values.max()).map { l -> sorted.map { it.id }.filter { layerOf.getValue(it) == l }.toMutableList() }
    val preds = edges.groupBy({ it.toId }, { it.fromId })
    val succs = edges.groupBy({ it.fromId }, { it.toId })
    fun sweep(order: Int, neighbours: Map<String, List<String>>) {
        val index = HashMap<String, Int>()
        columns.forEach { col -> col.forEachIndexed { i, id -> index[id] = i } }
        val rank = if (order > 0) columns.indices else columns.indices.reversed()
        for (l in rank) {
            val col = columns[l]
            val bary = col.associateWith { id ->
                val n = neighbours[id].orEmpty().filter { layerOf.getValue(it) != l }
                if (n.isEmpty()) index.getValue(id).toDouble() else n.map { index.getValue(it) }.average()
            }
            col.sortBy { bary.getValue(it) }
            col.forEachIndexed { i, id -> index[id] = i }
        }
    }
    repeat(4) { sweep(1, preds); sweep(-1, succs) }

    // Size every box from its measured text.
    fun size(card: BoardCard): Pair<List<String>, Float> {
        val meta = listOf(statusLabel(card.status), card.owner).filter { it.isNotBlank() }.joinToString(" - ")
        val jobs = dependencyIds(card).filter { it !in byId }.map { "waits: $it" }
        var textWidth = config.maxTextWidth
        var title = wrapBoardText(card.title.ifBlank { card.id }, textWidth, metrics)
        while (title.size > config.maxTitleLines && textWidth < config.maxTextWidth * 2.5f) {
            textWidth *= 1.2f
            title = wrapBoardText(card.title.ifBlank { card.id }, textWidth, metrics)
        }
        val jobLines = jobs.flatMap { wrapBoardText(it, textWidth, metrics) }
        val lines = listOf(card.id) + title + listOf(meta).filter { it.isNotBlank() } + jobLines
        return lines to lines.maxOf { metrics.width(it) } + 2 * config.padX
    }
    val sizes = sorted.associate { it.id to size(it) }
    fun heightOf(id: String) = sizes.getValue(id).first.size * config.lineHeight + 2 * config.padY
    val colHeights = columns.map { col -> col.sumOf { heightOf(it).toDouble() }.toFloat() + config.rowGap * (col.size - 1).coerceAtLeast(0) }
    val total = colHeights.max()
    val initialNodes = mutableListOf<BoardGraphNode>()
    var x = config.margin
    columns.forEachIndexed { l, col ->
        val colWidth = col.maxOf { sizes.getValue(it).second }
        var y = config.margin + (total - colHeights[l]) / 2f
        for (id in col) {
            val (lines, w) = sizes.getValue(id)
            initialNodes += BoardGraphNode(id, byId.getValue(id).status, lines, l, x, y, w, heightOf(id))
            y += heightOf(id) + config.rowGap
        }
        x += colWidth + config.layerGap
    }
    val initialById = initialNodes.associateBy { it.id }
    val colNodes = initialNodes.groupBy { it.layer }
    val colLeft = colNodes.mapValues { (_, list) -> list.minOf { it.x } }
    val colRight = colNodes.mapValues { (_, list) -> list.maxOf { it.right } }
    val laneStep = (config.rowGap * 0.85f).coerceAtLeast(10f)
    val gapOffset = (config.layerGap * 0.35f).coerceIn(8f, config.layerGap * 0.45f)
    val graphBottom = initialNodes.maxOf { it.y + it.height }
    var topLanes = 0
    var bottomLanes = 0
    var gapDetourIndex = 0
    val rawRoutes = edges.mapNotNull { edge ->
        val from = initialById[edge.fromId] ?: return@mapNotNull null
        val to = initialById[edge.toId] ?: return@mapNotNull null
        if (from.id == to.id) {
            val colList = colNodes.getValue(from.layer)
            val idx = colList.indexOfFirst { it.id == from.id }
            val above = if (idx > 0) colList[idx - 1] else null
            val laneY = if (above != null) (above.y + above.height + from.y) / 2f else from.y - laneStep
            val rx = from.x + from.width * 0.72f
            val lx = from.x + from.width * 0.28f
            BoardGraphRoute(edge, listOf(BoardGraphPoint(rx, from.y), BoardGraphPoint(rx, laneY), BoardGraphPoint(lx, laneY), BoardGraphPoint(lx, from.y)), curved = false)
        } else if (from.layer >= to.layer) {
            val stagger = (gapDetourIndex++ % 3 - 1) * (config.layerGap * 0.08f)
            val exitX = colRight.getValue(from.layer) + gapOffset + stagger
            val enterX = colLeft.getValue(to.layer) - gapOffset - stagger
            val laneY = graphBottom + laneStep * (++bottomLanes)
            BoardGraphRoute(
                edge,
                listOf(
                    BoardGraphPoint(from.right, from.centerY),
                    BoardGraphPoint(exitX, from.centerY),
                    BoardGraphPoint(exitX, laneY),
                    BoardGraphPoint(enterX, laneY),
                    BoardGraphPoint(enterX, to.centerY),
                    BoardGraphPoint(to.x, to.centerY),
                ),
                curved = false,
            )
        } else if (to.layer > from.layer + 1) {
            val loY = minOf(from.centerY, to.centerY) - 4f
            val hiY = maxOf(from.centerY, to.centerY) + 4f
            val mids = initialNodes.filter { it.layer > from.layer && it.layer < to.layer }
            val blocked = mids.any { it.y <= hiY && it.y + it.height >= loY }
            if (!blocked) {
                BoardGraphRoute(edge, listOf(BoardGraphPoint(from.right, from.centerY), BoardGraphPoint(to.x, to.centerY)), curved = true)
            } else {
                val midTop = mids.minOf { it.y }
                val midBottom = mids.maxOf { it.y + it.height }
                val avgY = (from.centerY + to.centerY) / 2f
                val goTop = kotlin.math.abs(avgY - midTop) <= kotlin.math.abs(midBottom - avgY)
                val stagger = (gapDetourIndex++ % 3 - 1) * (config.layerGap * 0.08f)
                val exitX = colRight.getValue(from.layer) + gapOffset + stagger
                val enterX = colLeft.getValue(to.layer) - gapOffset - stagger
                val laneY = if (goTop) midTop - laneStep * (++topLanes) else midBottom + laneStep * (++bottomLanes)
                BoardGraphRoute(
                    edge,
                    listOf(
                        BoardGraphPoint(from.right, from.centerY),
                        BoardGraphPoint(exitX, from.centerY),
                        BoardGraphPoint(exitX, laneY),
                        BoardGraphPoint(enterX, laneY),
                        BoardGraphPoint(enterX, to.centerY),
                        BoardGraphPoint(to.x, to.centerY),
                    ),
                    curved = false,
                )
            }
        } else {
            BoardGraphRoute(edge, listOf(BoardGraphPoint(from.right, from.centerY), BoardGraphPoint(to.x, to.centerY)), curved = true)
        }
    }
    val allX = initialNodes.flatMap { listOf(it.x, it.right) } + rawRoutes.flatMap { r -> r.points.map { it.x } }
    val allY = initialNodes.flatMap { listOf(it.y, it.y + it.height) } + rawRoutes.flatMap { r -> r.points.map { it.y } }
    val shiftX = (config.margin - allX.min()).coerceAtLeast(0f)
    val shiftY = (config.margin - allY.min()).coerceAtLeast(0f)
    val nodes = if (shiftX == 0f && shiftY == 0f) initialNodes
        else initialNodes.map { it.copy(x = it.x + shiftX, y = it.y + shiftY) }
    val routes = if (shiftX == 0f && shiftY == 0f) rawRoutes
        else rawRoutes.map { r -> r.copy(points = r.points.map { p -> BoardGraphPoint(p.x + shiftX, p.y + shiftY) }) }
    val finalWidth = (allX.max() + shiftX + config.margin).coerceAtLeast(x - config.layerGap + config.margin + shiftX)
    val finalHeight = (allY.max() + shiftY + config.margin).coerceAtLeast(total + 2 * config.margin + shiftY)
    return BoardGraph(nodes, edges, finalWidth, finalHeight, routes)
}
