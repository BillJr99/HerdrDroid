package com.billmongan.herdrdroid.store

import com.billmongan.herdrdroid.herdr.Pane

/**
 * Pinned sessions, one line each, in the order they were pinned: "server|#paneId<tab>label". The id keeps a pin through a
 * rename; the label finds the pane again after a restart that gave it another id. Before 2.2.17 a line was "server|label".
 */
object Pins {
    private fun idKey(serverId: String, pane: Pane) = "$serverId|#${pane.id}"
    private fun labelKey(serverId: String, pane: Pane) = "$serverId|${pane.tabLabel}"
    private fun line(serverId: String, pane: Pane) = "${idKey(serverId, pane)}\t${pane.tabLabel}"

    private fun matches(line: String, serverId: String, pane: Pane) =
        line.substringBefore('\t') == idKey(serverId, pane) || line == labelKey(serverId, pane)

    /** Where [pane] stands among the pins (0 is the first pinned), or null when it is not pinned. */
    fun rank(pins: Set<String>, serverId: String, pane: Pane): Int? =
        pins.indexOfFirst { matches(it, serverId, pane) }.takeIf { it >= 0 }

    fun isPinned(pins: Set<String>, serverId: String, pane: Pane) = rank(pins, serverId, pane) != null

    /** The pin set after pinning (at the end) or unpinning [pane]; unpinning drops the old label key too. */
    fun toggle(pins: Set<String>, serverId: String, pane: Pane): Set<String> =
        if (isPinned(pins, serverId, pane)) pins.filterNotTo(LinkedHashSet()) { matches(it, serverId, pane) }
        else pins + line(serverId, pane)

    /**
     * Brings the pins of [serverId] up to date with its complete pane list, each in its place: a pin whose label is now on
     * one other pane follows it (a restart), else it stays with its pane and takes the new label (a rename).
     */
    fun migrate(pins: Set<String>, serverId: String, panes: List<Pane>): Set<String> {
        val out = LinkedHashSet<String>()
        for (saved in pins) {
            val key = saved.removePrefix("$serverId|")
            if (key == saved) { out += saved; continue }
            if (!key.startsWith("#")) {
                val now = panes.filter { it.tabLabel == key }
                if (now.isEmpty()) out += saved else now.forEach { out += line(serverId, it) }
                continue
            }
            val id = key.drop(1).substringBefore('\t')
            val label = key.substringAfter('\t', "")
            val here = panes.firstOrNull { it.id == id }
            val namesake = if (label.isBlank() || here?.tabLabel == label) null else panes.singleOrNull { it.tabLabel == label }
            val pane = namesake ?: here
            out += if (pane == null) saved else line(serverId, pane)
        }
        return out
    }
}
