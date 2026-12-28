package com.billmongan.herdrdroid.herdr

import java.time.Instant
import org.json.JSONObject
import org.json.JSONTokener

// The server reports limits by tab. The pane list shares them only within that server.
// [none]: the server listed its holds and this pane has none, which is more than not knowing.
data class PaneQuotaHold(val until: Instant?, val observed: Instant, val none: Boolean = false) {
    fun active(now: Instant) = !none && now >= observed && (until == null || now < until)

    /** Not read again for two minutes (2.2.32): it stays, but says how old it is. */
    fun old(now: Instant) = now >= observed.plusSeconds(120)
}

/** How long the holds last read stand in for a hold file that can't be read; after that nobody knows. */
internal const val HOLDS_KEPT_SECONDS = 300L

internal const val HOLDS_MARK = "@@herdrdroid-holds@@"

// Only the reset and a bounded tab identifier leave the server. Never return the source on error.
// "{}" says there are no holds; a file that can't be read prints nothing, so the app keeps what it had.
internal const val PANE_HOLD_SCRIPT = """
import json, os, re, stat, time
out = {}
try:
    path = os.path.expanduser("~/agents/tasks/pane-cooldown.json")
    if stat.S_ISREG(os.lstat(path).st_mode):
        with open(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as f:
            data = f.read(65537)
        rows = json.loads(data[:65536])
        for key, row in rows.items():
            if not isinstance(row, dict) or row.get("sticky") is not True or "until" not in row:
                continue
            tab, until = row.get("tab"), row["until"]
            if not isinstance(tab, str) or not re.fullmatch("[A-Za-z0-9_.-]{1,64}", tab) or key != "limit/" + tab:
                continue
            if until is None or (type(until) in (int, float) and time.time() < until <= 9999999999):
                out[tab] = until if until is None else int(until)
except FileNotFoundError:
    pass
except Exception:
    out = None
if out is not None:
    print(json.dumps(out if len(out) <= 128 else {}))
"""

/** The holds in [text], or null when it isn't an answer. */
internal fun paneHolds(text: String, now: Instant): Map<String, PaneQuotaHold>? {
    if (text.isBlank() || text.length > 16384) return null
    val tokens = JSONTokener(text)
    val rows = runCatching {
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' && it.length() <= 128 }
    }.getOrNull() ?: return null
    return buildMap {
        for (tab in rows.keys()) {
            val until = when (val value = rows.opt(tab)) {
                JSONObject.NULL -> null
                is Int, is Long -> (value as Number).toLong().takeIf { it in 1..9999999999L }?.let(Instant::ofEpochSecond) ?: continue
                else -> continue
            }
            val hold = PaneQuotaHold(until, now)
            if (hold.active(now)) put(tab, hold)
        }
    }
}

internal fun shareAgentHolds(matched: List<Pane>): List<Pane> {
    // A sticky limit on any tab holds the same agent on this server. Antigravity's
    // independent model groups need the selected model's usage to establish a shared hold.
    fun sharedKey(p: Pane) = QuotaProfiles.key(p.agent)?.takeUnless { p.isProbe || it == "agy" || it == "gemini" }
    val shared = matched.filter { it.quotaHold != null }.groupBy(::sharedKey).mapValues { (_, rows) ->
        rows.maxBy { it.quotaHold?.until ?: java.time.Instant.MAX }.quotaHold
    }
    return matched.map { pane ->
        sharedKey(pane)?.let { shared[it] }?.let { pane.copy(quotaHold = it) } ?: pane
    }
}
