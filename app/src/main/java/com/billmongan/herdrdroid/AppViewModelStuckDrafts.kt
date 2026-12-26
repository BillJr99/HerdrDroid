package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 2.3.6 (hd236-drafts C): "Send stuck drafts", on by default. A draft that sits unchanged in an agent's input
 * box for [QUIET_MS] is sent by the app itself, so text typed at the computer is not left hanging. The switch is
 * the user's own: nothing here overrides it, and every send still goes through the same guarded Enter as a tap.
 *
 * Never fires, whatever this is set to: while a question, approval, picker, password, code or shell prompt is on
 * screen; into a shell; on placeholder or hint text; on a slash or `!` command; or twice for one text.
 */
internal class StuckDrafts(private val app: Application) {
    private val store by lazy { app.getSharedPreferences("stuck-drafts", Context.MODE_PRIVATE) }

    var on by mutableStateOf(store.getBoolean("on", true))
        private set

    fun change(to: Boolean) { on = to; store.edit().putBoolean("on", to).apply() }
}

/** How long a draft must sit unchanged before the app sends it on its own (2.3.6 C). */
internal const val STUCK_DRAFT_QUIET_MS = 20_000L
