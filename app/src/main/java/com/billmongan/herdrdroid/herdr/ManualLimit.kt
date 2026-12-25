package com.billmongan.herdrdroid.herdr

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

enum class LimitUnit { DOLLARS, TOKENS, REQUESTS }

enum class LimitPeriod(val one: String, val unit: ChronoUnit) {
    HOURS("hour", ChronoUnit.HOURS), DAYS("day", ChronoUnit.DAYS), WEEKS("week", ChronoUnit.WEEKS), MONTHS("month", ChronoUnit.MONTHS)
}

/**
 * Whose use counts: one pane's folder ([dir]), one [model], or one account (a [provider] in one OpenCode, [store]), which
 * several panes can share. A null field takes any, so a target with none is all of OpenCode on the server.
 */
data class LimitTarget(val store: String? = null, val provider: String? = null, val model: String? = null, val dir: String? = null) {
    fun covers(row: UseRow, folder: String?): Boolean = covers(ModelRef(row.store, row.provider, row.model), folder)

    fun covers(ref: ModelRef?, folder: String?): Boolean = (dir == null || dir == folder) &&
        (store == null || store == ref?.store) && (provider == null || provider == ref?.provider) && (model == null || model == ref?.model)

    /** For the screen: a name that looks like a secret is masked there, and stays whole for matching. */
    val name: String get() = redactSecrets(when {
        dir != null -> "panes in " + (dir.trimEnd('/').substringAfterLast('/').ifEmpty { "/" })
        model != null -> model + inStore
        provider != null -> provider + inStore
        else -> "all of OpenCode"
    })

    private val inStore: String get() = store?.takeIf { it.isNotEmpty() }?.let { " in $it" }.orEmpty()
}

/**
 * 2.3.1: a limit the user set where none can be read. [anchor]: one reset, on the user's clock in [zone]; the others
 * follow every [every] [period]s before and after it. Without one the window rolls. It only warns, unless [hold].
 */
data class ManualLimit(
    val id: String, val target: LimitTarget, val amount: Double, val unit: LimitUnit,
    val every: Int = 1, val period: LimitPeriod = LimitPeriod.DAYS,
    val anchor: LocalDateTime? = null, val zone: String = ZoneId.systemDefault().id, val hold: Boolean = false,
) {
    private fun at(nowMs: Long): ZonedDateTime =
        Instant.ofEpochMilli(nowMs).atZone(runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault()))

    /** The reset [k] periods after [anchor], always counted from it, so a month that lacks the 31st does not move the next. */
    private fun reset(first: ZonedDateTime, k: Long) = first.plus(k * every, period.unit)

    private fun window(nowMs: Long): Pair<ZonedDateTime, ZonedDateTime?> {
        val now = at(nowMs)
        val first = anchor?.atZone(now.zone) ?: return now.minus(every.toLong(), period.unit) to null
        var k = Math.floorDiv(period.unit.between(first, now), every.toLong())
        while (reset(first, k).isAfter(now)) k--
        while (!reset(first, k + 1).isAfter(now)) k++
        return reset(first, k) to reset(first, k + 1)
    }

    /** When the use that counts at [nowMs] began. */
    fun startsAt(nowMs: Long): Long = window(nowMs).first.toInstant().toEpochMilli()

    /** The next reset after [nowMs]; null for a rolling limit, which frees up bit by bit. */
    fun resetsAt(nowMs: Long): Long? = window(nowMs).second?.toInstant()?.toEpochMilli()

    /** The window's length in seconds, for pace (2.3.5): [every] [period]s, a month counted as 30 days. */
    internal fun durationSeconds(): Long = every * when (period) {
        LimitPeriod.HOURS -> 3_600L
        LimitPeriod.DAYS -> 86_400L
        LimitPeriod.WEEKS -> 604_800L
        LimitPeriod.MONTHS -> 2_592_000L
    }

    /** The latest a limit that was hit at [hitMs] can last. */
    fun freeAfter(hitMs: Long): Long = resetsAt(hitMs) ?: at(hitMs).plus(every.toLong(), period.unit).toInstant().toEpochMilli()

    /** "$10 a day for acme", "2M tokens per 5 hours for all of OpenCode". */
    val label: String get() = amountText(amount, unit) +
        (if (every == 1) " ${if (period == LimitPeriod.HOURS) "an" else "a"} ${period.one}" else " per $every ${period.one}s") + " for " + target.name
}

/** Dollars for a million tokens. A blank price above [above] prompt tokens is the usual one. */
data class ModelPrice(
    val store: String, val provider: String, val model: String,
    val input: Double, val output: Double, val cacheRead: Double, val cacheWrite: Double,
    val above: Long? = null, val inputAbove: Double? = null, val outputAbove: Double? = null,
    val cacheReadAbove: Double? = null, val cacheWriteAbove: Double? = null,
) {
    val ref: ModelRef get() = ModelRef(store, provider, model)

    /** The four rates for one [UseRow], with its above-threshold prices when its tier is high. */
    internal fun rates(row: UseRow): Rates {
        val high = above != null && row.tier >= above
        fun rate(usual: Double, long: Double?) = if (high) long ?: usual else usual
        return Rates(rate(input, inputAbove), rate(cacheRead, cacheReadAbove), rate(cacheWrite, cacheWriteAbove), rate(output, outputAbove))
    }

    /** OpenCode counts reasoning beside the output, and it costs the same. */
    fun cost(row: UseRow): Double = rates(row).let {
        (row.input * (it.input ?: 0.0) + row.cacheRead * (it.cachedInput ?: 0.0) + row.cacheWrite * (it.cacheWrite ?: 0.0) +
            (row.output + row.reasoning) * (it.output ?: 0.0)) / 1_000_000.0
    }
}

/** What the user set for one server's OpenCode. */
data class UseSettings(val limits: List<ManualLimit> = emptyList(), val prices: List<ModelPrice> = emptyList()) {
    fun priceOf(row: UseRow): ModelPrice? = prices.firstOrNull { it.ref == ModelRef(row.store, row.provider, row.model) }

    fun toJson(): String = JSONObject()
        .put("limits", JSONArray(limits.map { l ->
            JSONObject().put("id", l.id).put("store", l.target.store).put("provider", l.target.provider).put("model", l.target.model).put("dir", l.target.dir)
                .put("amount", l.amount).put("unit", l.unit.name).put("every", l.every).put("period", l.period.name)
                .put("anchor", l.anchor?.toString()).put("zone", l.zone).put("hold", l.hold)
        }))
        .put("prices", JSONArray(prices.map { p ->
            JSONObject().put("store", p.store).put("provider", p.provider).put("model", p.model)
                .put("in", p.input).put("out", p.output).put("read", p.cacheRead).put("write", p.cacheWrite).put("above", p.above)
                .put("inAbove", p.inputAbove).put("outAbove", p.outputAbove).put("readAbove", p.cacheReadAbove).put("writeAbove", p.cacheWriteAbove)
        })).toString()

    companion object {
        /** A row that can't be read is left out; the others stay. */
        fun parse(json: String): UseSettings {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return UseSettings()
            fun <T : Any> rows(name: String, read: (JSONObject) -> T): List<T> = root.optJSONArray(name)?.let { a ->
                (0 until a.length()).mapNotNull { i -> runCatching { read(a.getJSONObject(i)) }.getOrNull() }
            }.orEmpty()
            fun JSONObject.text(name: String) = if (isNull(name)) null else getString(name)
            fun JSONObject.dollars(name: String) = if (isNull(name)) null else getDouble(name)
            return UseSettings(
                rows("limits") { o ->
                    ManualLimit(o.getString("id"), LimitTarget(o.text("store"), o.text("provider"), o.text("model"), o.text("dir")),
                        o.getDouble("amount").also { require(it > 0) }, LimitUnit.valueOf(o.getString("unit")),
                        o.getInt("every").also { require(it > 0) }, LimitPeriod.valueOf(o.getString("period")),
                        o.text("anchor")?.let(LocalDateTime::parse), o.getString("zone"), o.getBoolean("hold"))
                },
                rows("prices") { o ->
                    ModelPrice(o.getString("store"), o.getString("provider"), o.getString("model"),
                        o.getDouble("in"), o.getDouble("out"), o.getDouble("read"), o.getDouble("write"),
                        if (o.isNull("above")) null else o.getLong("above"),
                        o.dollars("inAbove"), o.dollars("outAbove"), o.dollars("readAbove"), o.dollars("writeAbove"))
                },
            )
        }
    }
}

/** A sum of use. [estimated]: part of it was worked out from prices the user set. [unpriced]: models whose dollars nobody knows. */
data class UseAmount(val value: Double, val estimated: Boolean = false, val unpriced: List<String> = emptyList()) {
    /** Nothing in it is known: not the same as no use. */
    val unknown: Boolean get() = value == 0.0 && unpriced.isNotEmpty()
}

/** The user's price wins over the cost OpenCode noted, which is 0 for a provider it has no price for. */
internal fun useAmount(rows: List<UseRow>, unit: LimitUnit, settings: UseSettings): UseAmount = when (unit) {
    LimitUnit.TOKENS -> UseAmount(rows.sumOf { it.tokens }.toDouble())
    LimitUnit.REQUESTS -> UseAmount(rows.sumOf { it.requests }.toDouble())
    LimitUnit.DOLLARS -> {
        // Pairs, not a map: two hours of the same use are equal rows and both count.
        val priced = rows.map { it to settings.priceOf(it) }
        UseAmount(priced.sumOf { (row, p) -> p?.cost(row) ?: row.cost }, priced.any { (_, p) -> p != null },
            priced.filter { (row, p) -> p == null && row.uncosted > 0 }.map { (row, _) -> redactSecrets(row.model) }.distinct())
    }
}

/** "$3.10", "1.2M tokens", "84 requests". */
internal fun amountText(value: Double, unit: LimitUnit): String {
    fun short(v: Double, digits: Int) = String.format(Locale.US, "%,.${digits}f", v).let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
    return when (unit) {
        LimitUnit.DOLLARS -> "$" + if (value == Math.floor(value)) short(value, 0) else if (value < 0.01) "0.01".let { "$it or less" } else String.format(Locale.US, "%,.2f", value)
        LimitUnit.TOKENS -> when {
            value >= 999_950 -> short(value / 1_000_000, 1) + "M"
            value >= 1_000 -> short(value / 1_000, 1) + "k"
            else -> short(value, 0)
        } + " tokens"
        LimitUnit.REQUESTS -> short(value, 0) + if (value == 1.0) " request" else " requests"
    }
}

/** One limit against the use read: null [percent] when the use, or its price, is not known. */
data class LimitUse(val limit: ManualLimit, val used: UseAmount?, val percent: Double?) {
    /**
     * As a quota window, for the places that show and hold by one. [QuotaItem.realPercent] is what holds a pane go by:
     * nothing, unless the user turned the hold on.
     */
    fun item(nowMs: Long): QuotaItem? = percent?.let { p ->
        QuotaItem(limit.label, p, limit.resetsAt(nowMs)?.let { Instant.ofEpochMilli(it).toString() },
            estimated = used?.estimated == true, realPercent = if (limit.hold) p else 0.0, manual = true,
            durationSeconds = limit.durationSeconds())
    }
}

internal fun limitUse(limit: ManualLimit, use: OpenCodeUse?, settings: UseSettings, nowMs: Long): LimitUse {
    // A window read before its reset says nothing of the one after it, and neither does a read older than its own window.
    val rows = use?.takeIf { limit.freeAfter(it.at) > nowMs }?.windows?.get(limit.id) ?: return LimitUse(limit, null, null)
    val used = useAmount(rows, limit.unit, settings)
    return LimitUse(limit, used, if (used.unknown) null else used.value / limit.amount * 100)
}

/** The provider said a limit was reached at [at]; [until] is the latest it can last, null when no limit of the user's says. */
data class SpendLimitHit(val provider: String, val at: Long, val until: Long?)

/** Two days, as every other reading: what was said longer ago says nothing of now. */
private const val HIT_MAX_AGE_MS = 48 * 3_600_000L

/** What the provider said last of a pane on [ref], while it still counts: no later reply went through, and the window has not passed. */
internal fun spendLimitHit(use: OpenCodeUse?, ref: ModelRef?, paneId: String?, settings: UseSettings, nowMs: Long): SpendLimitHit? {
    if (use == null) return null
    val said = ref?.let { r -> use.providers.firstOrNull { it.store == r.store && it.provider == r.provider } }
    val seen = use.panes.entries.filter { it.value.store == ref?.store && it.value.provider == ref?.provider }.map { it.key } + listOfNotNull(paneId)
    val at = maxOf(said?.hitAt ?: 0L, seen.maxOfOrNull { use.screenHits[it] ?: 0L } ?: 0L)
    if (at == 0L || at <= (said?.okAt ?: 0L)) return null
    val until = settings.limits.filter { it.unit == LimitUnit.DOLLARS && it.target.covers(ref, it.target.dir) }.maxOfOrNull { it.freeAfter(at) }
    if (nowMs >= (until ?: (at + HIT_MAX_AGE_MS))) return null
    return SpendLimitHit(redactSecrets(ref?.provider ?: "OpenCode"), at, until)
}

/**
 * What to show as the quota of a pane that has none of its own. [real], a figure its agent reported, always wins; then
 * what the provider said; then the user's limits. With none it is null, never 0%.
 */
internal fun manualReading(real: QuotaReading?, use: OpenCodeUse?, settings: UseSettings, paneId: String, folder: String, nowMs: Long): QuotaReading? {
    if (real?.plan != null) return real
    if (use == null) return null
    val ref = use.panes[paneId]
    spendLimitHit(use, ref, paneId, settings, nowMs)?.let { hit ->
        return QuotaReading(use.at, listOf(QuotaItem("${hit.provider} spend limit", 100.0, hit.until?.let { Instant.ofEpochMilli(it).toString() })))
    }
    val items = settings.limits.filter { it.target.covers(ref, folder) }.mapNotNull { limitUse(it, use, settings, nowMs).item(use.at) }
    // A limit that holds is not hidden by a fuller one that only warns.
    val shown = items.filter { it.realUsedPercent() >= com.billmongan.herdrdroid.quota.QUOTA_HOLD_PERCENT }.ifEmpty { items }
    return shown.takeIf { it.isNotEmpty() }?.let { list -> QuotaReading(use.at, list, estimated = list.any { it.estimated }).current(nowMs) }
}

/** A point of a chart. [estimated] parts are drawn dashed. */
data class PlotPoint(val at: Long, val value: Double, val estimated: Boolean = false)

internal const val PLOT_MS = 7 * 86_400_000L

/**
 * The last week as [limit] saw it: at each step the use of its window up to then, in percent. Without a limit, the
 * [unit]s of the 24 hours before each step. Points whose dollars nobody knows are left out.
 */
internal fun usePlot(use: OpenCodeUse, target: LimitTarget, limit: ManualLimit?, unit: LimitUnit, settings: UseSettings): List<PlotPoint> {
    if (use.cut) return emptyList()
    // A folder's use is sent beside the total, not added to it.
    val rows = use.series.filter { it.dir == target.dir && target.covers(it.row, it.dir) }
    if (rows.isEmpty()) return emptyList()
    val byStep = rows.groupBy { it.at }.toSortedMap().map { (at, list) -> at to list.map { it.row } }
    val from = maxOf(use.at - PLOT_MS, byStep.first().first)
    val steps = generateSequence(use.at) { it - use.step }.takeWhile { it >= from }.toList().asReversed()
    return steps.mapNotNull { at ->
        val start = limit?.startsAt(at) ?: (at - 86_400_000L)
        // A step that began before the window, or has not ended, counts whole: the chart is no finer than its steps.
        val sum = useAmount(byStep.filter { (t, _) -> t + use.step > start && t <= at }.flatMap { it.second }, unit, settings)
        if (sum.unknown) null else PlotPoint(at, if (limit == null) sum.value else sum.value / limit.amount * 100, sum.estimated)
    }
}
