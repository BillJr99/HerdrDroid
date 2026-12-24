package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.TmpSendOutcome
import com.billmongan.herdrdroid.herdr.TmpOpenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * S5 sibling composer-sheet host (PLAN 3.4, s5-agent-screen-caller-agy-1210): wraps the send-mode
 * [NewTmpPaneDialog] for one captured [TmpSendOrigin] and delegates the single open-and-send to an
 * injectable suspending callback. No menu is exposed by this file, and nothing here is wired into
 * AgentScreen or the view model yet; the eventual production caller mounts it beside the other
 * dialogs and supplies the real flow.
 *
 * The delegated flow owns every side effect that matters: the guarded send itself, clearing the
 * origin draft only on acknowledgement, and registering the offer. This host never clears a draft
 * and never registers an offer; it only routes outcomes (clear open state and dismiss handled by
 * the caller-visible [onDismiss] after Sent/StaleOrigin, stay open for read-only recovery
 * otherwise) and surfaces the flow's refusal text through [onRefused] for the eventual caller to
 * render. The current server/pane identity is re-checked immediately before delegating, so a
 * sheet whose origin was switched away dismisses without ever calling the flow.
 */

/** Immutable snapshot of the origin chat captured when the sheet was requested. */
internal data class TmpSendOrigin(
    val serverId: String,
    val serverLabel: String,
    val paneId: String,
    val ownerLabel: String,
    val text: String,
)

/**
 * The sibling send sheet for [origin], keyed so each origin starts with fresh dialog state.
 *
 * [onSend] is the typed, injectable flow invocation `(origin, selection) -> outcome`; it runs in
 * a scope remembered inside `key(origin)`, so changing the origin (or leaving composition)
 * cancels an in-flight send before its outcome can touch the newer sheet.
 * [onRefused] receives the flow's refusal text (or a short local reason for a stale origin) for
 * the eventual production caller to render; this host itself draws no notice.
 */
@Composable
internal fun AgentTmpSendHost(
    vm: AppViewModel,
    origin: TmpSendOrigin,
    onSend: suspend (TmpSendOrigin, TmpSendSelection) -> TmpSendOutcome,
    onDismiss: () -> Unit,
    onRefused: (String) -> Unit = {},
) {
    key(origin) {
        val scope = rememberCoroutineScope()
        var launching by remember { mutableStateOf(false) }
        NewTmpPaneDialog(
            vm = vm,
            serverId = origin.serverId,
            serverLabel = origin.serverLabel,
            sendPreview = origin.text,
            onOpenAndSend = { selection ->
                if (launching) return@NewTmpPaneDialog
                // Re-check the live origin before delegating: a switched-away server or pane
                // must never reach the flow, however fresh the sheet looks.
                if (vm.current?.id != origin.serverId || (vm.screen as? Screen.Agent)?.paneId != origin.paneId) {
                    onRefused("The origin pane changed. Nothing was sent.")
                    onDismiss()
                    return@NewTmpPaneDialog
                }
                launching = true
                scope.launch {
                    val outcome = try {
                        onSend(origin, selection)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        onRefused(tmpNotReadyText(TmpOpenState.Unknown))
                        return@launch
                    } finally {
                        launching = false
                    }
                    when (outcome) {
                        is TmpSendOutcome.Sent -> {
                            vm.clearTmpOpenState(origin.serverId)
                            onDismiss()
                        }
                        is TmpSendOutcome.StaleOrigin -> onDismiss()
                        is TmpSendOutcome.Refused -> onRefused(outcome.why)
                        is TmpSendOutcome.NotReady -> onRefused(tmpNotReadyText(outcome.state))
                        is TmpSendOutcome.StaleTarget -> onRefused(outcome.why ?: "The ready target could not be verified.")
                        is TmpSendOutcome.Uncertain -> onRefused("The send may have gone through. Waiting for ${outcome.target.agentName}.")
                        TmpSendOutcome.Busy -> onRefused("Another send is already running.")
                    }
                }
            },
            onDismiss = onDismiss,
        )
    }
}

/** Human-readable refusal for a non-Ready open state; never the data-class toString. */
private fun tmpNotReadyText(state: TmpOpenState): String = when (state) {
    TmpOpenState.Idle -> "The temporary pane is not open yet."
    TmpOpenState.Opening -> "The temporary pane is still opening."
    TmpOpenState.Unsupported -> "Temporary panes are not set up on this computer."
    TmpOpenState.Unknown -> "The last attempt is unsure; check its status before trying again."
    is TmpOpenState.Ready -> "Opened ${state.label}."
    is TmpOpenState.Starting -> "Opening ${state.label}… (still starting)"
    is TmpOpenState.AgentFailed -> "${state.label} could not start; its tab and row were kept."
    is TmpOpenState.Refused -> "Refused: ${state.why}"
    is TmpOpenState.Found -> "Found ${state.label}; open it to inspect before sending."
}
