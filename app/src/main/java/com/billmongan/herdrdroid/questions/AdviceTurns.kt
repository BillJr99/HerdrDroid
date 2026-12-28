package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.mutableStateMapOf
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status

internal const val ADVICE_CHAT_ONLY = "The coordinator answered in chat only"

/** Track successful sends only. A timeout, an idle pane or a different occupant cannot prove a turn ended. */
internal class AdviceTurns {
    private data class Turn(val target: Occupant, val working: Boolean = false, val ended: Boolean = false)
    private val turns = mutableStateMapOf<Pair<String, String>, Turn>()

    fun sent(server: String, batch: AdviceBatch) {
        retries.removeAll { it.first == server && it.second in batch.keys }
        val occupant = Occupant.of(batch.target)
        for (key in batch.keys) turns[server to key] = Turn(occupant)
    }

    /** Called after reading the files, so a saved answer always wins. */
    fun observe(server: String, unanswered: Set<String>, panes: List<Pane>) {
        retries.removeAll { it.first == server && it.second !in unanswered }
        for ((id, turn) in turns.toMap()) {
            if (id.first != server) continue
            val target = panes.singleOrNull { Occupant.of(it) == turn.target }
            when {
                id.second !in unanswered || target == null -> turns.remove(id)
                turn.ended -> Unit
                target.status == Status.WORKING -> turns[id] = turn.copy(working = true)
                turn.working && target.status in listOf(Status.IDLE, Status.DONE) && !target.backgroundBusy ->
                    turns[id] = turn.copy(ended = true)
            }
        }
    }

    private val retries = mutableSetOf<Pair<String, String>>()
    fun retry(server: String, key: String) {
        if (ended(server, key)) {
            turns.remove(server to key)
            retries.add(server to key)
        }
    }
    fun requested(server: String, key: String) = server to key in retries

    fun ended(server: String, key: String) = turns[server to key]?.ended == true
}
