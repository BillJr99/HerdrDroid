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

internal data class BoardGraph(val nodes: List<BoardGraphNode>, val edges: List<BoardGraphEdge>, val width: Float, val height: Float) {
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
    val nodes = mutableListOf<BoardGraphNode>()
    var x = config.margin
    columns.forEachIndexed { l, col ->
        val colWidth = col.maxOf { sizes.getValue(it).second }
        var y = config.margin + (total - colHeights[l]) / 2f
        for (id in col) {
            val (lines, w) = sizes.getValue(id)
            nodes += BoardGraphNode(id, byId.getValue(id).status, lines, l, x, y, w, heightOf(id))
            y += heightOf(id) + config.rowGap
        }
        x += colWidth + config.layerGap
    }
    return BoardGraph(nodes, edges, x - config.layerGap + config.margin, total + 2 * config.margin)
}
