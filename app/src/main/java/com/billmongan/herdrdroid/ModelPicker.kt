package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.TerminalFrame
import com.billmongan.herdrdroid.herdr.ModelSwitch
import com.billmongan.herdrdroid.herdr.StepPermit
import com.billmongan.herdrdroid.herdr.footerModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Owns the model dialog state and sequences its reads and inputs through the view model. */
internal class ModelPicker(
    private val vm: AppViewModel,
    private val connected: () -> Boolean,
    private val send: (
        paneId: String, frame: TerminalFrame?, text: String?, key: String?, step: StepPermit,
        delivered: () -> Unit, finished: () -> Unit, uncertain: () -> Unit,
    ) -> Unit,
) {
    /** 2.2.17: the models OpenCode's list showed after "Load the list", by pane; empty once it is closed or used. */
    var modelChoices by mutableStateOf<Map<String, List<String>>>(emptyMap())
        private set

    /** 2.2.17: the last result of a model change, by pane, for the model dialog (never "changed" unless read back). */
    var modelResult by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private fun modelResult(paneId: String, text: String) { modelResult = modelResult + (paneId to text); vm.flashNote(text) }

    /** The screen of [paneId] read until [ok] holds, up to [tries] reads half a second apart; null when it never did. */
    private suspend fun screenWhen(paneId: String, tries: Int, ok: (String) -> Boolean): String? {
        repeat(tries) {
            delay(modelPollMs)
            vm.guardScreenRead(paneId) { vm.readPane(paneId) }
            if (vm.paneTextPane == paneId && ok(vm.paneText)) return vm.paneText
        }
        return null
    }
    @Volatile internal var modelPollMs = 500L

    /** Whether [paneId] now shows [requested] as its model, read back from the screen, and the result noted. */
    private suspend fun confirmModel(paneId: String, requested: String, before: String?) {
        val pane = vm.pane(paneId) ?: return
        var shown: String? = null
        val text = screenWhen(paneId, 10) { t ->
            shown = footerModel(pane.agent, t)
            shown != null && ModelSwitch.readBack(requested, before, shown) ==
                ModelSwitch.ReadBack.CONFIRMED
        }
        val after = if (text != null) shown else footerModel(pane.agent, vm.paneText)
        val r = ModelSwitch.readBack(requested, before, after)
        modelResult(paneId, ModelSwitch.readBackNote(pane.agentName, requested, r, after))
        // 2.2.33: a name the agent didn't know can leave its own list open (pi): it is closed.
        if (r != ModelSwitch.ReadBack.CONFIRMED) vm.closeAgentMenu(paneId)
    }

    /** 2.2.17: a typed model name for an agent whose /model takes one: sent, then read back. */
    fun changeModelByName(paneId: String, name: String) {
        val pane = vm.pane(paneId) ?: return
        val cmd = ModelSwitch.freeTextCommand(pane.agent, name)
        if (cmd == null) { modelResult(paneId, "Not sent: ${pane.agentName}'s model command takes no typed name, or that isn't a model name."); return }
        val before = vm.models[paneId]
        modelResult = modelResult - paneId
        vm.runCommand(paneId, cmd) { vm.viewModelScope.launch { confirmModel(paneId, name.trim(), before) } }
    }

    /** 2.2.17: opens OpenCode's /models and lists what it shows (kept in [modelChoices] until used or closed). */
    fun loadOpenCodeModels(paneId: String) {
        val pane = vm.pane(paneId) ?: return
        if (ModelSwitch.support(pane.agent)?.kind != ModelSwitch.Kind.GUIDED) return
        modelResult = modelResult - paneId
        vm.runCommand(paneId, "/models") {
            vm.viewModelScope.launch {
                val text = screenWhen(paneId, 12) { ModelSwitch.openCodeRows(it) != null }
                val rows = text?.let { ModelSwitch.openCodeRows(it) }
                if (rows.isNullOrEmpty()) modelResult(paneId, "OpenCode's model list didn't open, or couldn't be read. Check Terminal.")
                else modelChoices = modelChoices + (paneId to rows)
            }
        }
    }

    /**
     * 2.2.17: searches for [label], presses Enter only when the first row matches, and confirms the
     * choice from the footer. A definite refusal can close the list with Esc. When a write may have
     * reached the pane, the result asks the user to check Terminal before sending anything else.
     */
    fun chooseOpenCodeModel(paneId: String, label: String) {
        if (vm.pane(paneId) == null) return
        val query = ModelSwitch.guidedQuery(label)
        modelChoices = modelChoices - paneId
        if (query == null) {
            vm.viewModelScope.launch { modelResult(paneId, "Not sent: that isn't a model name." + openCodeListNote(paneId)) }
            return
        }
        val before = vm.models[paneId]
        vm.viewModelScope.launch {
            suspend fun frame(): TerminalFrame? { vm.readTerminalPane(paneId); return vm.terminalFrame(paneId) }
            var open = frame()
            for (i in 0 until 5) if (open == null) { delay(400); open = frame() }
            if (open == null) {
                modelResult(paneId, "Not sent: OpenCode's screen could not be read, so the model list's state is unknown. Nothing was selected."); return@launch
            }
            if (ModelSwitch.openCodeRows(open.text) == null) {
                modelResult(paneId, "Not sent: OpenCode's model list is not open any more."); return@launch
            }
            when (modelStep(paneId, open, query, null)) {
                StepOutcome.Delivered -> {}
                StepOutcome.Refused -> {
                    modelResult(paneId, "Couldn't type the search into OpenCode. Nothing was selected." + openCodeListNote(paneId)); return@launch
                }
                // The paste had started, so it may still be typed: no Esc is queued after an uncertain
                // step, and the note does not claim any close state. Check the pane in Terminal.
                StepOutcome.Uncertain -> {
                    modelResult(paneId, "The search into OpenCode was not confirmed; it may still have been typed. Check the pane in Terminal."); return@launch
                }
            }
            val typedText = screenWhen(paneId, 8) { ModelSwitch.firstRowIs(it, label) }
            val f2 = frame()
            if (typedText == null || f2 == null || !ModelSwitch.firstRowIs(f2.text, label)) {
                val first = f2?.let { ModelSwitch.openCodeRows(it.text)?.firstOrNull() }
                // The note itself is the honest close state ("" only when verified closed): never a
                // boolean, so an unreadable screen is reported as may still be shown, review H1.
                val note = openCodeListNote(paneId)
                modelResult(paneId, "Not changed: the first match for \"$label\" was ${first?.let { "\"$it\"" } ?: "not found"}, so Enter was not pressed." +
                    note.ifEmpty { " The list was closed." })
                return@launch
            }
            when (modelStep(paneId, f2, null, "enter")) {
                StepOutcome.Delivered -> confirmModel(paneId, label, before)
                StepOutcome.Refused -> modelResult(paneId, "Couldn't press Enter in OpenCode. Nothing was selected." + openCodeListNote(paneId))
                // The Enter had started, so it may still have gone through: no Esc is queued after an
                // uncertain step, and the note does not claim any close state. Check the model in Terminal.
                StepOutcome.Uncertain -> modelResult(paneId, "Enter was not confirmed; it may still have gone through. Check the model in Terminal.")
            }
        }
    }

    /** 2.2.17: how long one model-pick step waits for its send to finish (a test can shorten it). */
    @Volatile internal var modelStepTimeoutMs = 10_000L

    /**
     * 2.2.17: how one model-pick step ended, read from the step's own delivered/finished/uncertain record
     * and [StepPermit], never the global error banner (review M2). A step's send is ephemeral (never replayed)
     * and pinned to a [StepPermit] the step revokes at its timeout, so a write not yet admitted is provably
     * not sent; one already admitted or failed after write start is explicitly uncertain.
     */
    private enum class StepOutcome {
        /** The input was delivered. */
        Delivered,
        /** The send was refused, dropped, or revoked before any write started: nothing reached the pane. */
        Refused,
        /** The write had already started, so it may still reach the pane even though the step gave up on it. */
        Uncertain,
    }

    /** 2.2.17: one step of a model pick: paste [typed], or send [key], and how it ended. */
    private suspend fun modelStep(paneId: String, f: TerminalFrame?, typed: String?, key: String?): StepOutcome {
        if (typed != null && typed.isEmpty()) return StepOutcome.Refused
        val k = if (typed == null) key ?: return StepOutcome.Refused else null
        val finished = CompletableDeferred<Unit>()
        val delivered = CompletableDeferred<Unit>()
        val uncertain = AtomicBoolean(false)
        val step = StepPermit()
        send(paneId, f, typed, k, step, { delivered.complete(Unit) }, { finished.complete(Unit) }) {
            uncertain.set(true)
        }
        if (withTimeoutOrNull(modelStepTimeoutMs) { finished.await() } == null) {
            // Revoke any unstarted write: if none was admitted yet, nothing can reach the pane; wait
            // briefly for the pre-write check to unwind so a follow-up Esc doesn't queue behind it.
            if (step.revoke()) withTimeoutOrNull(2_000) { finished.await() }
        }
        return when {
            delivered.isCompleted -> StepOutcome.Delivered
            uncertain.get() -> StepOutcome.Uncertain
            !finished.isCompleted && step.admitted -> StepOutcome.Uncertain
            else -> StepOutcome.Refused
        }
    }

    /**
     * 2.2.17: close OpenCode's model list with Esc; null when it is (now) verified closed, else why it is
     * not known to be closed: "esc" the key could not be sent, "unconfirmed" the Esc had already started
     * when the step gave up (it may still have gone through), "shown" the list is still on screen after
     * it, "unknown" the screen could not be read before or after it, so nothing is claimed about the list.
     */
    private suspend fun escOpenCodeList(paneId: String): String? {
        if (!connected()) return "esc"
        vm.readTerminalPane(paneId)
        val f = vm.terminalFrame(paneId) ?: return "unknown"
        if (ModelSwitch.openCodeRows(f.text) == null) return null
        when (modelStep(paneId, f, null, "esc")) {
            StepOutcome.Delivered -> {}
            StepOutcome.Refused -> return "esc"
            StepOutcome.Uncertain -> return "unconfirmed"
        }
        vm.readTerminalPane(paneId)
        val after = vm.terminalFrame(paneId) ?: return "unknown"
        return if (ModelSwitch.openCodeRows(after.text) != null) "shown" else null
    }

    /** 2.2.17: what a failed pick's note says about OpenCode's list: "" when it is verified closed, else the honest state. */
    private suspend fun openCodeListNote(paneId: String): String = when (escOpenCodeList(paneId)) {
        null -> ""
        "esc" -> " Esc could not be sent, so OpenCode's list is still open; close it in Terminal."
        "unconfirmed" -> " Esc was not confirmed, so OpenCode's list may still be open; close it in Terminal."
        "unknown" -> " OpenCode's list could not be read after Esc, so it may still be shown; close it in Terminal."
        else -> " OpenCode's list is still shown after Esc; close it in Terminal."
    }

    /** 2.2.17: closes OpenCode's model list with Esc when the dialog is dismissed, also after a failed pick (review H1). */
    fun closeOpenCodeModels(paneId: String) {
        modelChoices = modelChoices - paneId
        val pane = vm.pane(paneId) ?: return
        if (ModelSwitch.support(pane.agent)?.kind != ModelSwitch.Kind.GUIDED) return
        vm.viewModelScope.launch { escOpenCodeList(paneId) }
    }
}
