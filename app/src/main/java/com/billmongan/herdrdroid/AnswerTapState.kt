package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.Choice

/**
 * 2.3.6 (the user: "after I push approve it sits with the button greyed out like it is thinking about
 * sending"): which choice was tapped on which card, so the card can show it at once.
 *
 * Owns the state and nothing else; [AppViewModel] keeps the property so existing readers of
 * `tappedChoices` still work. The tap sets it before any read or send begins and it clears when the answer
 * settles, never before the server has been told, so a button is never grey without a reason and never
 * says "Sent" before the server confirmed it.
 */
internal class AnswerTapState {
    data class Tapped(val server: String, val paneId: String, val keys: String, val label: String)

    var choices by mutableStateOf<Set<Tapped>>(emptySet())
        private set

    /** Mark [choice] on this card, replacing whatever was tapped there before. */
    fun mark(server: String?, paneId: String, choice: Choice) {
        if (server == null) return
        choices = choices.filterNot { it.server == server && it.paneId == paneId }.toSet() +
            Tapped(server, paneId, choice.keys, choice.label)
    }

    /** Replace every mark at once (for the state's setter). */
    fun replaceAll(value: Set<Tapped>) {
        choices = value
    }

    /** Clear the card's mark, leaving other panes alone. */
    fun clear(server: String, paneId: String) {
        choices = choices.filterNot { it.server == server && it.paneId == paneId }.toSet()
    }
}
