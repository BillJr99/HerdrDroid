package com.billmongan.herdrdroid.herdr

/**
 * Temporary panes (pane-features-PLAN 3.2, 4.3, S2): the pure model the app uses to recognise a
 * temporary pane and to guard the temporary close route.
 *
 * A temporary pane's label matches `^[a-z][a-z0-9-]*-tmp[0-9]+$` exactly. The close route is
 * offered only when the server registry (the probe/status `tmp` list) holds an entry with both
 * that exact label and the exact tab ID: a label alone never suffices, so a same-label tab owned
 * by someone else, or a base tab, can never be taken for the registered temporary pane. The
 * generic base-tab close route is not changed by this model.
 */
data class TmpPaneEntry(
    val label: String,
    val tabId: String,
    val owner: String = "",
    val card: String = "",
    val live: Boolean = false,
)

object TmpPane {
    private val LABEL = Regex("""^[a-z][a-z0-9-]*-tmp[0-9]+$""")

    /** True when [label] has the exact temporary-pane label format. */
    fun isTmpLabel(label: String): Boolean = LABEL.matches(label)

    /** The registry entry for this exact label and tab ID, or null. Matches on both, never label alone. */
    fun registered(entries: List<TmpPaneEntry>, label: String, tabId: String): TmpPaneEntry? =
        entries.firstOrNull { it.label == label && it.tabId == tabId }?.takeIf { isTmpLabel(it.label) }

    /** True when the temporary close route may be offered for this label and tab ID. */
    fun canCloseTmpPane(entries: List<TmpPaneEntry>, label: String, tabId: String): Boolean =
        registered(entries, label, tabId) != null
}
