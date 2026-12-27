package com.billmongan.herdrdroid.herdr

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONTokener

/**
 * A quota figure as the rows show it: percent used, when that was read, the [window] it is of, when known, and
 * whether it is only the last known one ([QuotaReading.past]) or was read on another server ([QuotaReading.from]).
 * [offline]: see [QuotaReading.offline].
 */
data class PaneQuotaReading(val usedPercent: Double, val observedAt: Instant, val window: String? = null, val past: Boolean = false,
    val from: String? = null, val offline: Boolean = false, /** 2.3.0: an estimated figure (between two real readings); shown italic. */
    val estimated: Boolean = false,
    /** 2.3.0: the last real percent behind this figure, for hold and notice comparisons. */
    val realPercent: Double? = null,
    /** 2.3.1: a percent of a limit the user set. */
    val manual: Boolean = false)

internal const val QUOTA_COMMAND_LIMIT = 1024
internal const val QUOTA_OUTPUT_LIMIT = 64 * 1024
internal const val QUOTA_TIMEOUT_SECONDS = 3L

internal fun parsePaneQuotas(text: String, now: Instant): Map<String, PaneQuotaReading> {
    val root = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: org.json.JSONException) {
        null
    } ?: return emptyMap()
    return buildMap {
        root.keys().forEach { id ->
            val row = root.optJSONObject(id) ?: return@forEach
            val percent = (row.opt("used_percent") as? Number)?.toDouble() ?: return@forEach
            if (!percent.isFinite() || percent !in 0.0..100.0) return@forEach
            val timestamp = row.opt("observed_at") as? String ?: return@forEach
            val observed = try {
                Instant.parse(timestamp)
            } catch (_: java.time.format.DateTimeParseException) {
                return@forEach
            }
            if (observed.epochSecond < 0 || observed > now.plusSeconds(300)) return@forEach
            val window = (row.opt("window") as? String)?.let(::quotaWindowName)
                ?.takeIf { it in setOf("5h", "day", "week", "month") }
            put(id, PaneQuotaReading(percent, observed, window))
        }
    }
}

internal class PaneQuotaSource(
    private val currentConnection: () -> Any?,
    private val read: suspend (String, Any) -> Pair<Int, ByteArray>,
    private val monotonicTime: () -> Long = System::nanoTime,
    private val wallTime: () -> Instant = Instant::now,
) {
    private data class Sample(
        val connection: Any,
        val command: String,
        val poll: UsagePoll,
        val at: Long,
        val occupants: Set<Occupant>,
        val readings: Map<Occupant, PaneQuotaReading>,
    )

    private val lock = Mutex()
    private var cached: Sample? = null

    suspend fun decorate(
        panes: List<Pane>,
        command: String?,
        connection: Any?,
        request: UsageRequest = UsageRequest.NORMAL,
        verifyPanes: suspend () -> List<Pane>,
    ): List<Pane> = lock.withLock {
        val configured = command?.takeIf { it.isNotBlank() && it.length <= QUOTA_COMMAND_LIMIT && it.none(Char::isISOControl) }
        if (configured == null || connection == null || currentConnection() !== connection) {
            cached = null
            return@withLock panes
        }
        val now = monotonicTime() / 1_000_000L
        val previous = cached?.takeIf { it.connection === connection && it.command == configured }
        val poll = previous?.poll ?: UsagePoll()
        val occupants = panes.asSequence().filterNot(Pane::isProbe).map(Occupant::of).filter { it.stable }.toSet()
        val newOccupant = previous != null && now - previous.at >= 60_000L &&
            occupants.any { it !in previous.occupants && it !in previous.readings }
        val sample = if (previous != null && !newOccupant && !poll.due(now, request)) previous else {
            val last = previous?.readings.orEmpty()
            var failed = false
            var noChannel = false
            val provenReadings = try {
                val (exit, bytes) = read(configured, connection)
                noChannel = exit == NO_CHANNEL
                val readings = if (exit == 0 && bytes.size <= QUOTA_OUTPUT_LIMIT)
                    parsePaneQuotas(bytes.toString(Charsets.UTF_8), wallTime()) else emptyMap()
                if (readings.isEmpty() || currentConnection() !== connection) last.also { failed = true }
                else {
                    val verified = verifyPanes().filterNot(Pane::isProbe).groupBy(Pane::id)
                    panes.filterNot(Pane::isProbe).mapNotNull { pane ->
                        val live = verified[pane.id]?.singleOrNull()
                        if (live == null || !hasStableOccupant(pane) || !sameOccupant(pane, live)) null
                        else readings[pane.id]?.let { Occupant.of(pane) to it }
                    }.toMap()
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                failed = true
                last
            }
            poll.finish(now, if (failed) emptyList() else provenReadings.values.map {
                UsageWindow(it.window?.let(::durationOf), it.usedPercent)
            }, noChannel)
            Sample(connection, configured, poll, now, occupants, provenReadings).also { cached = it }
        }
        if (currentConnection() !== connection) return@withLock panes
        val own = panes.associateWith { pane -> sample.readings[Occupant.of(pane)]?.takeUnless { pane.isProbe } }
        val shared = accountReadings(own)
        panes.map { pane ->
            // The shared figure comes from the same per-pane payload, so it is still a per-pane
            // reading: only the saved quota report can prove an account-wide one.
            val quota = own[pane]?.let { shared[QuotaProfiles.key(pane.agent)] ?: it }
            if (quota == null) pane else pane.copy(quotaReading = quota)
        }
    }
}

/**
 * One figure per account (2.2.19, the user: "each Claude shows a different quota"). Every pane of one known agent
 * on a server shares that agent's account, the same rule the app's own readings follow ([QuotaProfiles.key]),
 * so the newest reading any of them has stands for all of them. A per-pane figure, such as one session's
 * context use, can then never make two panes of the same account disagree. Agents with no quota profile
 * (shells, free-route panes on different providers) keep their own figures.
 */
internal fun accountReadings(own: Map<Pane, PaneQuotaReading?>): Map<String, PaneQuotaReading> =
    own.entries.mapNotNull { (pane, r) -> r?.let { QuotaProfiles.key(pane.agent)?.to(it) } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, rs) -> rs.maxWith(compareBy<PaneQuotaReading> { it.observedAt }.thenBy { it.usedPercent }) }

/**
 * The one quota figure for [pane]'s agent (2.2.20): the title, the agent list, the drawer, the servers list and, through
 * the same [usage], the Usage screen and the Held badge. [usage] is what is known of the account now
 * ([com.billmongan.herdrdroid.AppViewModel.quotaFor]); its highest plan window shows, and nothing when it has none.
 * A provider with several model groups (Antigravity) shows the figure of the group the pane's [model] is in, so it
 * changes when the pane switches model; with no readable model it shows none, never another group's figure. Any
 * other account keeps its whole-account plan when the model is unknown or names something outside its groups.
 * [offline]: the pane's server can't be reached, for a figure of the pane's own.
 * A missing account report must not turn a pane context reading into a plan percentage.
 */
internal fun shownPaneQuota(usage: QuotaReading?, pane: Pane, model: String? = null, offline: Boolean = false): PaneQuotaReading? = when {
    // An ungrouped account keeps its plan when the model is unknown; a grouped one stays silent,
    // because another group's figure would not be this pane's.
    usage != null -> {
        val item = usage.planForModel(model)
            ?: if (QuotaProfiles.forAgent(pane.agent)?.groupedModels == true) null else usage.plan
        item?.let { PaneQuotaReading(it.usedPercent, Instant.ofEpochMilli(usage.at), quotaWindowName(it.label), usage.past, usage.from, usage.offline, it.estimated || usage.estimated, it.realUsedPercent(), it.manual) }
    }
    QuotaProfiles.noPlan(pane.agent) -> null
    QuotaProfiles.forAgent(pane.agent)?.reportOnly == true -> null
    else -> pane.quotaReading?.copy(offline = offline)
}
