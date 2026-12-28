package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.HermesTelegramScreen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt

/** One slow read can take fifteen seconds. Time alone never combines two readable prompts. */
private const val TOGETHER = 20_000L

internal fun Prompt.hermesApprovalText(): String? = when {
    hermesTelegram -> hermesCommand ?: parts?.command?.takeIf { it.isNotBlank() && !terminalReview && choices.any { c -> c.label == "Allow once" } }
    hermesCutApproval || hermesExpandCommand || clipped || terminalReview || hermesClarify -> null
    else -> hermesCommand ?: parts?.command?.takeIf { approvalIdentity != null && it.isNotBlank() }
}

/** Only for comparing displays. A line break can be a word split, a lost space, or an actual newline.
 * Between two non-space characters the possible space counts must overlap. Tabs stay literal. */
internal fun sameHermesCommand(a: String?, b: String?): Boolean {
    if (a.isNullOrEmpty() || b.isNullOrEmpty()) return false
    if ('\n' !in a && '\n' !in b) return a == b
    var i = 0
    var j = 0
    while (i < a.length || j < b.length) {
        val startA = i
        val startB = j
        var spacesA = 0
        var spacesB = 0
        while (i < a.length && (a[i] == ' ' || a[i] == '\n')) if (a[i++] == ' ') spacesA++
        while (j < b.length && (b[j] == ' ' || b[j] == '\n')) if (b[j++] == ' ') spacesB++
        if (spacesA > j - startB || spacesB > i - startA) return false
        if (a.getOrNull(i++) != b.getOrNull(j++)) return false
    }
    return true
}

private fun QuestionEntry.readable() = state == EntryState.READY && prompt != null
private fun QuestionEntry.command() = if (readable()) prompt?.hermesApprovalText() else null

/** The map hides a row only. The feed keeps observing both panes and their independent answer targets. */
internal fun hermesCopies(entries: List<QuestionEntry>): Map<String, String> {
    val open = entries.filter { it.state != EntryState.ANSWERED }
    val main = open.filter { it.source.pane.agent == "hermes" }
    val telegram = open.filter { HermesTelegramScreen.identified(it.source.pane) }
    if (main.isEmpty() || telegram.isEmpty()) return emptyMap()
    val pairs = mutableMapOf<String, String>()
    fun matches(a: QuestionEntry, b: QuestionEntry): Boolean {
        if (a.source.serverId != b.source.serverId) return false
        if (a.readable() && b.readable()) return sameHermesCommand(a.command(), b.command())
        return (a.command() != null || b.command() != null) && kotlin.math.abs(a.since - b.since) <= TOGETHER
    }
    for (t in telegram) {
        val m = main.singleOrNull { matches(t, it) } ?: continue
        if (telegram.count { matches(it, m) } != 1) continue
        if (t.readable()) pairs[m.key] = t.key else pairs[t.key] = m.key
    }
    return pairs
}

/** Track alerts while the panes wait, independently of whether the Questions page is open. */
internal class HermesApprovalAlerts {
    private data class Alert(val telegram: Boolean, val command: String?, val since: Long)
    private val live = mutableMapOf<Pair<String, String>, Alert>()

    fun forget(key: Pair<String, String>) { live.remove(key) }

    fun show(server: String, pane: Pane, prompt: Prompt?, since: Long): Boolean {
        val telegram = HermesTelegramScreen.identified(pane)
        if (!telegram && pane.agent != "hermes") return true
        val key = server to pane.id
        val command = prompt?.hermesApprovalText()
        if (prompt != null && command == null) {
            forget(key)
            return true
        }
        val other = live.filter { (id, a) -> id.first == server && a.telegram != telegram &&
            if (a.command != null && command != null) sameHermesCommand(a.command, command)
            else (a.command != null || command != null) && kotlin.math.abs(a.since - since) <= TOGETHER }
        if (other.size == 1) return false
        live[key] = Alert(telegram, command, since)
        return true
    }
}
