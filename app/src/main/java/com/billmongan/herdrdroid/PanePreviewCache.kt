package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.AppViewModel.PanePreview

/** The key a pane's prefetched screen lives under, so one server's pane never reads another's. */
internal fun panePreviewKey(server: String, paneId: String) = "$server|$paneId"

/**
 * Drops prefetched screens whose pane [live] no longer reports (gone, replaced or changed), then
 * the oldest while over [limit]. Returns the keys removed.
 */
internal fun prunePanePreviews(
    previews: MutableMap<String, PanePreview>,
    limit: Int,
    live: (String, PanePreview) -> Boolean,
): List<String> {
    val dropped = mutableListOf<String>()
    previews.entries.removeAll { (key, preview) ->
        if (live(key, preview)) return@removeAll false
        dropped += key
        true
    }
    while (previews.size > limit) {
        val oldest = previews.entries.minByOrNull { it.value.capturedAt }?.key ?: break
        if (previews.remove(oldest) != null) dropped += oldest
    }
    return dropped
}
