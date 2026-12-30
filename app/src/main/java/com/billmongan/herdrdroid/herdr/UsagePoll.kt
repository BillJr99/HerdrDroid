package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.quota.reportWindows

internal enum class UsageRequest { NORMAL, OPEN, PULL }

internal data class UsageWindow(val seconds: Long?, val percent: Double?, val reset: Long? = null)

internal fun QuotaReading.windows() = items.map {
    UsageWindow(it.durationSeconds ?: durationOf(it.label), it.usedPercent, it.resets?.let { r -> resetMillis(r, at) })
}

private const val MINUTE = 60_000L

/** One schedule per read, even when the answer describes several providers or windows. */
internal class UsagePoll {
    private var last: Long? = null
    private var failures = 0
    private var interval = 0L
    private var reset: Long? = null
    private var nearLimit = false
    private var busy = false

    @Synchronized fun due(now: Long, request: UsageRequest, floor: Long = 0): Boolean {
        if (busy) return false
        val elapsed = now - (last ?: return true)
        if (elapsed < 0) return true
        if (request == UsageRequest.PULL) return elapsed >= 15_000
        if (interval == MINUTE || failures > 0) return elapsed >= interval
        if (request == UsageRequest.OPEN && elapsed > 2 * MINUTE) return true
        return reset?.let { now >= it } == true || elapsed >= if (nearLimit) 5 * MINUTE else maxOf(interval, floor)
    }

    @Synchronized fun start(now: Long, request: UsageRequest, floor: Long = 0): Boolean {
        if (!due(now, request, floor)) return false
        busy = true
        return true
    }

    @Synchronized fun finish(now: Long, windows: List<UsageWindow>, noChannel: Boolean = false, retrySoon: Boolean = false) {
        busy = false
        last = now
        if (noChannel) {
            interval = MINUTE
            return
        }
        reset = windows.mapNotNull { it.reset }.filter { it > now }.minOrNull()
        nearLimit = windows.any { (it.percent ?: 0.0) >= 90 }
        failures = if (windows.isEmpty()) minOf(3, failures + 1) else 0
        interval = MINUTE * (windows.minOfOrNull {
            when (it.seconds ?: 0L) {
                in 0..18_000L -> 5
                in 18_001..86_400L -> 15
                in 86_401..604_800L -> 30
                else -> 60
            }
        } ?: when (failures) { 1 -> 5; 2 -> 15; else -> 30 })
        // A healthy weekly provider must not delay recovery of a missing Claude reading.
        if (retrySoon && failures == 0) interval = minOf(interval, 5 * MINUTE)
    }
}

internal class UsagePolls {
    var now: () -> Long = System::currentTimeMillis
    val report = UsagePoll()
    val provider = UsagePoll()
    private val agents = java.util.concurrent.ConcurrentHashMap<QuotaProfile, UsagePoll>()
    fun agent(profile: QuotaProfile) = if (profile.reportOnly) report else agents.getOrPut(profile) { UsagePoll() }

    fun reportRead(json: String?, noChannel: Boolean = false) {
        val time = now()
        val result = json?.let { reportWindows(it, time) }
        report.finish(time, result?.windows.orEmpty(), noChannel, retrySoon = result?.retryClaude == true)
    }
}

internal suspend fun Herdr.pollQuota(ids: List<String>, profile: QuotaProfile, front: Boolean, request: UsageRequest): QuotaReading? {
    if (profile.reportOnly) return readQuota(ids, profile)
    val poll = usagePolls.agent(profile)
    if (!poll.start(usagePolls.now(), request, profile.everyMs(front))) return null
    var reading: QuotaReading? = null
    var noChannel = false
    try {
        val live = try {
            liveQuota(ids, profile)
        } catch (e: HerdrError) {
            if (e.exit != NO_CHANNEL) throw e
            noChannel = true
            null
        }
        val result = withReportFallback(profile, live)
        // A cached report can fill the display but cannot make a failed command or footer a success.
        if (live != null) reading = result
        return result
    } catch (e: kotlinx.coroutines.CancellationException) {
        noChannel = true
        throw e
    } finally {
        poll.finish(usagePolls.now(), reading?.windows().orEmpty(), noChannel)
    }
}
