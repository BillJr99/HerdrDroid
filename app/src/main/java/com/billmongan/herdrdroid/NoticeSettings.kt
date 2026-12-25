package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.AdviceMode
import com.billmongan.herdrdroid.store.AppPrefs

/**
 * The notice settings: cross-server messaging, the coordinator's advice, approval notices, run-as-me,
 * and the hours each notice may be repeated in one session.
 *
 * Extracted from [AppViewModel] when that file reached its size budget. Every property keeps the name
 * the screens, the plugins and the tests use; [AppViewModel] holds the same members and delegates here.
 *
 * @param republish called after a change that the notice loop and the agent-messaging session must hear about.
 */
internal class NoticeSettings(
    private val prefs: AppPrefs,
    private val republish: () -> Unit,
) {
    /** 2.1.4: "Tell agents about cross-server messaging". It only acts while cross-server messaging is on. */
    var crossServerNotice by mutableStateOf(prefs.crossServerNotice)
        private set

    fun changeCrossServerNotice(on: Boolean) {
        crossServerNotice = on
        prefs.crossServerNotice = on
        republish()
    }

    /** 2.1.4: "Skip agents at or above X% of quota" for the notice; 100 never skips. */
    var crossServerNoticeQuota by mutableStateOf(
        com.billmongan.herdrdroid.herdr.CrossServerNotice.clampThreshold(prefs.crossServerNoticeQuota))
        private set

    private var coordinatorAdviceOff by mutableStateOf(prefs.coordinatorAdviceOff)

    private var coordinatorAdviceIdle by mutableStateOf(prefs.coordinatorAdviceIdle)

    fun coordinatorAdvice(server: String): AdviceMode = when (server) {
        in coordinatorAdviceOff -> AdviceMode.NEVER
        in coordinatorAdviceIdle -> AdviceMode.IDLE
        else -> AdviceMode.ALWAYS
    }

    fun coordinatorAdviceEnabled(server: String): Boolean = coordinatorAdvice(server) != AdviceMode.NEVER

    fun changeCoordinatorAdvice(server: String, mode: AdviceMode) {
        coordinatorAdviceOff = if (mode == AdviceMode.NEVER) coordinatorAdviceOff + server else coordinatorAdviceOff - server
        coordinatorAdviceIdle = if (mode == AdviceMode.IDLE) coordinatorAdviceIdle + server else coordinatorAdviceIdle - server
        prefs.coordinatorAdviceOff = coordinatorAdviceOff
        prefs.coordinatorAdviceIdle = coordinatorAdviceIdle
    }

    /** 2.2.33: "Tell agents how you answer", the servers where it is on. Installing the Approvals plugin turns it on. */
    var approvalNoticeServers by mutableStateOf(prefs.approvalNoticeServers)
        private set

    fun changeApprovalNotice(server: String, on: Boolean) {
        approvalNoticeServers = if (on) approvalNoticeServers + server else approvalNoticeServers - server
        prefs.approvalNoticeServers = approvalNoticeServers
        republish()
    }

    var runAsMeServers by mutableStateOf(prefs.runAsMeServers)
        private set

    fun changeRunAsMe(server: String, on: Boolean) {
        runAsMeServers = if (on) runAsMeServers + server else runAsMeServers - server
        prefs.runAsMeServers = runAsMeServers
    }

    /** 2.2.33: how often each notice may be repeated in one session, in hours; 0: once. */
    var crossServerNoticeHours by mutableStateOf(prefs.crossServerNoticeHours)
        private set
    var approvalNoticeHours by mutableStateOf(prefs.approvalNoticeHours)
        private set
    fun changeCrossServerNoticeHours(hours: Int) { crossServerNoticeHours = hours; prefs.crossServerNoticeHours = hours }
    fun changeApprovalNoticeHours(hours: Int) { approvalNoticeHours = hours; prefs.approvalNoticeHours = hours }

    /**
     * 2.2.19: "Ask before delivering agent messages". Off by default: a checked agent message is delivered
     * without a Yes/No question. On brings the 2.2.0 question back. Agents are told again either way.
     */
    var askBeforeAgentMessages by mutableStateOf(prefs.askBeforeAgentMessages)
        private set

    /**
     * 2.2.19: cross-server messaging was on before this version, whose default stops its Yes/No question, and
     * the user hasn't been told: a banner says so, with no dialog, until it is answered or the setting changes.
     */
    var agentMessagesDefaultUntold by mutableStateOf(prefs.agentMessagingEnabled && !prefs.askBeforeAgentMessagesChosen)
        private set

    fun changeAskBeforeAgentMessages(on: Boolean) {
        agentMessagesDefaultUntold = false
        askBeforeAgentMessages = on
        prefs.askBeforeAgentMessages = on
    }

    fun changeCrossServerNoticeQuota(percent: Int) {
        val v = com.billmongan.herdrdroid.herdr.CrossServerNotice.clampThreshold(percent)
        crossServerNoticeQuota = v
        prefs.crossServerNoticeQuota = v
    }
}
