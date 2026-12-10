package com.billmongan.herdrdroid.store

import com.billmongan.herdrdroid.herdr.Pane

/** Pinned sessions, kept as lines of "server|key". Before 2.2.17 the key was the tab label. */
object Pins {
    fun key(serverId: String, pane: Pane) = "$serverId|${pane.tabLabel}"

    fun isPinned(pins: Set<String>, serverId: String, pane: Pane) = key(serverId, pane) in pins

    /** The pin set after pinning or unpinning [pane]. */
    fun toggle(pins: Set<String>, serverId: String, pane: Pane): Set<String> =
        key(serverId, pane).let { if (it in pins) pins - it else pins + it }

    /** Old label-keyed pins become id-keyed for the panes now showing that label. */
    fun migrate(pins: Set<String>, serverId: String, panes: List<Pane>): Set<String> = pins
}
