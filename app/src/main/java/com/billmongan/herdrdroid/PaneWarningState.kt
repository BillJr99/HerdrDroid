package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.AppViewModel.PaneWarningDetail
import com.billmongan.herdrdroid.AppViewModel.PaneWarningReview
import com.billmongan.herdrdroid.AppViewModel.WarningReading
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneWarningResult
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.readWarningProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.billmongan.herdrdroid.herdr.paneWarningCommand
import com.billmongan.herdrdroid.herdr.paneWarningGuidance

/** Cached details and dismissal choices belong to one server, pane and occupant. */
internal class PaneWarningState {
    private data class WarningDismissal(val pane: Pane, val count: Int, val texts: Set<String>)
    /** 2.2.20: the last details read for one occupant, so a reopen shows them at once. */
    private data class CachedWarningDetails(val pane: Pane, val texts: List<String>)
    /** 2.2.20: a warning Hide by hand, undone by Show warnings. */
    private data class WarningHidden(val pane: Pane)

    private var warningDismissals by mutableStateOf<Map<Pair<String, String>, WarningDismissal>>(emptyMap())
    private var cachedWarningDetails by mutableStateOf<Map<Pair<String, String>, CachedWarningDetails>>(emptyMap())
    private var warningHidden by mutableStateOf<Map<Pair<String, String>, WarningHidden>>(emptyMap())

    fun count(serverId: String, pane: Pane, reading: WarningReading): Int? {
        val hidden = warningDismissals[serverId to pane.id]?.takeIf {
            it.pane.sameCardOccupant(pane) && (reading.texts != null || it.count == reading.count)
        }?.texts.orEmpty()
        val count = reading.texts?.count { it !in hidden } ?: (reading.count - hidden.size)
        return count.takeIf { it > 0 }
    }

    fun hidden(server: String, pane: Pane) =
        warningHidden[server to pane.id]?.pane?.sameCardOccupant(pane) == true

    fun hide(target: CardTarget) {
        warningHidden = warningHidden + ((target.server to target.pane.id) to WarningHidden(target.pane))
    }

    fun show(target: CardTarget) {
        warningHidden = warningHidden - (target.server to target.pane.id)
    }

    fun knownDetails(target: CardTarget): List<PaneWarningDetail> {
        val key = target.server to target.pane.id
        val known = cachedWarningDetails[key]?.takeIf { it.pane.sameCardOccupant(target.pane) }
        return known?.let { codexWarningDetails(target, it.texts) }.orEmpty()
    }

    fun record(target: CardTarget, texts: List<String>): List<PaneWarningDetail> {
        val key = target.server to target.pane.id
        cachedWarningDetails = cachedWarningDetails + (key to CachedWarningDetails(target.pane, texts))
        val previous = warningDismissals[key]?.takeIf { it.pane.sameCardOccupant(target.pane) }
        val hidden = previous?.texts.orEmpty().intersect(texts.toSet())
        if (hidden.isEmpty()) warningDismissals = warningDismissals - key
        else warningDismissals = warningDismissals + (key to WarningDismissal(target.pane, texts.size, hidden))
        return codexWarningDetails(target, texts)
    }

    fun dismiss(target: CardTarget, text: String, rawCount: Int?, shownCount: Int) {
        val key = target.server to target.pane.id
        val previous = warningDismissals[key]?.takeIf { it.pane.sameCardOccupant(target.pane) }?.texts.orEmpty()
        val count = rawCount ?: (shownCount + previous.size)
        warningDismissals = warningDismissals + (key to WarningDismissal(target.pane, count, previous + text))
    }

    fun refresh(server: String, readings: Map<String, WarningReading>) {
        warningDismissals = warningDismissals.mapNotNull { (key, dismissed) ->
            val revised = readings[key.second]?.takeIf { key.first == server }
                ?: return@mapNotNull key to dismissed
            if (!revised.pane.sameCardOccupant(dismissed.pane)) return@mapNotNull null
            val texts = revised.texts
            if (texts == null) {
                (key to dismissed).takeIf { revised.count == dismissed.count }
            } else {
                val remaining = dismissed.texts.intersect(texts.toSet())
                (key to WarningDismissal(revised.pane, revised.count, remaining)).takeIf { remaining.isNotEmpty() }
            }
        }.toMap()
        // 2.2.20: a hidden warning belongs to its occupant; a new session in the pane is not hidden.
        warningHidden = warningHidden.mapNotNull { (key, hidden) ->
            val revised = readings[key.second]?.takeIf { key.first == server }
                ?: return@mapNotNull key to hidden
            if (!revised.pane.sameCardOccupant(hidden.pane)) return@mapNotNull null
            key to hidden
        }.toMap()
    }

    /** The details of a Codex read, minus the ones this occupant dismissed (2.2.20: also the cached path). */
    private fun codexWarningDetails(target: CardTarget, texts: List<String>): List<PaneWarningDetail> {
        val hidden = warningDismissals[target.server to target.pane.id]
            ?.takeIf { it.pane.sameCardOccupant(target.pane) }?.texts.orEmpty()
        return texts.filterNot { it in hidden }.map { text ->
            PaneWarningDetail(text, target.pane.agent == "codex" &&
                text.contains("diagnostic logs", ignoreCase = true) &&
                text.contains("local database", ignoreCase = true))
        }
    }

    fun visibleWarningReview(target: CardTarget, texts: List<String>): PaneWarningReview {
        val hidden = warningDismissals[target.server to target.pane.id]
            ?.takeIf { it.pane.sameCardOccupant(target.pane) }?.texts.orEmpty()
        val details = texts.filterNot { it in hidden }.map { text ->
            val guide = paneWarningGuidance(target.pane.agent, text)
            PaneWarningDetail(text, false, guide?.label, guide?.instruction,
                canSubmitAction = paneWarningCommand(target.pane.agent, text) != null)
        }
        return PaneWarningReview(target.pane.id, details, issue = "No new warnings.".takeIf { details.isEmpty() })
    }
}

internal typealias WarningProbe = suspend (CardTarget, () -> Boolean) -> PaneWarningResult
internal typealias WarningReader = suspend (CardTarget, () -> Boolean, () -> Boolean) -> PaneWarningResult

internal suspend fun AppViewModel.probeWarnings(target: CardTarget, current: () -> Boolean) =
    target.client.readWarningProbe(target.pane, target.connection, tmpScriptBytes(), current)

internal val directWarningRead: WarningReader = { target, allowed, current ->
    target.client.readPaneWarnings(target.pane, target.connection, allowed, current)
}

/** Never hold the source's dispatch lock while opening or closing a separate session. */
internal suspend fun PaneWarningState.reviewWarnings(
    target: CardTarget, initial: PaneWarningReview, timeout: Long, poll: Long,
    current: () -> Boolean, active: () -> Boolean, allowed: () -> Boolean,
    acquire: () -> (() -> Unit)?, waiting: (Boolean) -> Unit,
    probe: WarningProbe?, read: WarningReader,
): PaneWarningReview? {
    val id = target.pane.id
    var started: Long? = null
    val temporary = probe?.takeIf { target.pane.agent == "codex" }
    while (current() && active()) {
        val busy = temporary != null && target.pane.status == Status.WORKING
        val release = if (!busy && allowed()) acquire() else null
        val result = if (release == null) PaneWarningResult.Busy else try {
            waiting(false)
            read(target, allowed, current)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            PaneWarningResult.Unavailable("The warning panel could not be read. Open it in Terminal.")
        } finally {
            release()
        }
        when (result) {
            PaneWarningResult.Busy -> {
                if (!current() || !active()) return null
                if (temporary != null) {
                    val found = try {
                        temporary(target) { current() && active() }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        PaneWarningResult.Unavailable("Could not read the temporary Codex pane.")
                    }
                    return when (found) {
                        is PaneWarningResult.Ready -> PaneWarningReview(id,
                            found.warnings.distinct().map { PaneWarningDetail(it, false) }, temporary = true)
                        else -> PaneWarningReview(id, retry = true, summary = initial.summary,
                            issue = (found as? PaneWarningResult.Unavailable)?.reason ?: "Temporary pane unavailable.")
                    }
                }
                val now = android.os.SystemClock.elapsedRealtime()
                val start = started
                if (start == null) started = now
                else if (now - start >= timeout) return initial.copy(loading = false, retry = true,
                    issue = "The pane is still working. Tap Try again to read the warnings.")
                waiting(true)
                delay(poll)
            }
            is PaneWarningResult.Unavailable -> return PaneWarningReview(id, issue = result.reason, summary = initial.summary)
            is PaneWarningResult.Ready -> {
                if (!allowed() || !current()) return null
                val details = record(target, result.warnings.distinct())
                return PaneWarningReview(id, details, issue = "No undismissed warnings.".takeIf { details.isEmpty() })
            }
        }
    }
    return null
}
