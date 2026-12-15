package com.billmongan.herdrdroid.herdr

/** Renames one session; a tab holding other panes keeps its name (issue 44). */
internal suspend fun Herdr.renameSession(pane: Pane, label: String, panesInTab: Int) {
    if (backend == Backend.CORE || panesInTab <= 1) return renameTab(pane.tabId, label)
    val command = cmd("pane", "rename", pane.id, label)
    val result = commands?.bulk(command) ?: transport.exec(command)
    if (result.exit != 0) {
        val msg = (result.err.ifBlank { result.out }).trim().lines().lastOrNull { it.isNotBlank() } ?: "exit ${result.exit}"
        throw HerdrError(msg, result.exit)
    }
}
