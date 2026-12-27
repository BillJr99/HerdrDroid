package com.billmongan.herdrdroid.herdr

/** The pane list snapshot with quota decoration. Split out of Herdr.kt, which has a file-size budget of its own. */

internal suspend fun Herdr.paneSnapshot(quotaCommand: String? = null): PaneSnapshot =
    kotlinx.coroutines.withContext(com.billmongan.herdrdroid.diag.ReadLabel("list-read")) {
        val connection = connectionIdentity
        val snapshot = panesRead()
        if (quotaCommand == null || !snapshot.complete) snapshot
        else snapshot.copy(panes = paneQuotas(snapshot.panes, quotaCommand, connection))
    }

internal suspend fun Herdr.paneQuotas(panes: List<Pane>, command: String, connection: Any?, request: UsageRequest = UsageRequest.NORMAL) =
    paneQuotaSource.decorate(panes, command, connection, request) {
        kotlinx.coroutines.withTimeoutOrNull(QUOTA_TIMEOUT_SECONDS * 1_000) {
            tuiPaneList().takeIf { it.raw == it.panes.size }?.panes
        }.orEmpty()
    }
