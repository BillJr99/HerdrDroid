package com.billmongan.herdrdroid.herdr

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONTokener

data class PaneQuotaReading(val usedPercent: Double, val observedAt: Instant)

internal const val QUOTA_COMMAND_LIMIT = 1024
internal const val QUOTA_OUTPUT_LIMIT = 64 * 1024
internal const val QUOTA_TIMEOUT_SECONDS = 3L
private const val POLL_INTERVAL_NANOS = 30_000_000_000L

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
            put(id, PaneQuotaReading(percent, observed))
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
        val at: Long,
        val readings: Map<Occupant, PaneQuotaReading>,
    )

    private val lock = Mutex()
    private var cached: Sample? = null

    suspend fun decorate(
        panes: List<Pane>,
        command: String?,
        connection: Any?,
        verifyPanes: suspend () -> List<Pane>,
    ): List<Pane> = lock.withLock {
        val configured = command?.takeIf { it.isNotBlank() && it.length <= QUOTA_COMMAND_LIMIT && it.none(Char::isISOControl) }
        if (configured == null || connection == null || currentConnection() !== connection) {
            cached = null
            return@withLock panes
        }
        val now = monotonicTime()
        val previous = cached
        val sample = if (previous != null && previous.connection === connection &&
            previous.command == configured && now - previous.at < POLL_INTERVAL_NANOS
        ) previous else {
            val provenReadings = try {
                val (exit, bytes) = read(configured, connection)
                val readings = if (exit == 0 && bytes.size <= QUOTA_OUTPUT_LIMIT)
                    parsePaneQuotas(bytes.toString(Charsets.UTF_8), wallTime()) else emptyMap()
                if (readings.isEmpty() || currentConnection() !== connection) emptyMap()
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
                emptyMap()
            }
            Sample(connection, configured, now, provenReadings).also { cached = it }
        }
        if (currentConnection() !== connection) return@withLock panes
        val own = panes.associateWith { pane -> sample.readings[Occupant.of(pane)]?.takeUnless { pane.isProbe } }
        val shared = accountReadings(own)
        panes.map { pane ->
            val quota = own[pane]?.let { shared[QuotaProfiles.key(pane.agent)] ?: it }
            if (quota == null) pane else pane.copy(quotaReading = quota)
        }
    }
}

/**
 * One figure per account (2.2.19, Bill: "each Claude shows a different quota"). Every pane of one known agent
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
 * The quick quota figure a pane's row shows (2.2.19, Bill: "Remember you have usage info already via the usage
 * window, you can refer to that for the quick quota view in the agents left menu"). When the app has a usage
 * reading for the pane's agent (the one the Usage screen lists), the row shows that reading's account figure,
 * the same on every pane of the agent, or nothing when it has no plan window; never a figure of the pane's own.
 * Only an agent the usage window has no data for falls back to the pane's own reading.
 */
internal fun shownPaneQuota(usage: QuotaReading?, pane: Pane): PaneQuotaReading? =
    if (usage == null) pane.quotaReading
    else planPercentExact(usage)?.let { PaneQuotaReading(it, Instant.ofEpochMilli(usage.at)) }
