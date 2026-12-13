package com.billmongan.herdrdroid.store

import com.billmongan.herdrdroid.herdr.Pane

/** Pinned sessions, kept as lines of "server|key". Before 2.2.17 the key was the tab label. */
object Pins {
    private fun idKey(serverId: String, pane: Pane) = "$serverId|#${pane.id}"
    private fun labelKey(serverId: String, pane: Pane) = "$serverId|${pane.tabLabel}"

    fun isPinned(pins: Set<String>, serverId: String, pane: Pane) =
        idKey(serverId, pane) in pins || labelKey(serverId, pane) in pins

    /** The pin set after pinning or unpinning [pane]; unpinning drops the old label key too. */
    fun toggle(pins: Set<String>, serverId: String, pane: Pane): Set<String> =
        if (isPinned(pins, serverId, pane)) pins - idKey(serverId, pane) - labelKey(serverId, pane)
        else pins + idKey(serverId, pane)

    /** Old label-keyed pins become id-keyed for the panes now showing that label. */
    fun migrate(pins: Set<String>, serverId: String, panes: List<Pane>): Set<String> =
        panes.filter { labelKey(serverId, it) in pins }.fold(pins) { acc, p -> acc - labelKey(serverId, p) + idKey(serverId, p) }
}
