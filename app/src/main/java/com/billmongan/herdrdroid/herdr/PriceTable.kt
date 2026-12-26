package com.billmongan.herdrdroid.herdr

/**
 * 2.3.5 (hd235-usage): the one price table, in dollars per million tokens, for the models the Usage screen
 * prices. [DATE] is the day the figures were checked; [SOURCES] names the public price page each provider's
 * figures came from. The figures are a starting point and are always shown marked as an estimate.
 *
 * A model's four prices are input, cached input, cache write and output. A null price means the provider does not
 * publish one (or this table does not have it): the app says "price not known" for that kind, never $0 and never a
 * guess. A kind with no tokens at a missing price is exactly $0. A model on a subscription plan carries
 * [PriceRow.note] "covered by your plan": the app still shows what the API would have cost, and says so once. Free
 * routes and free local models are $0.
 */
internal data class PriceRow(
    val provider: String,
    val model: String,
    val input: Double?,
    val cachedInput: Double?,
    val cacheWrite: Double?,
    val output: Double?,
    val note: String? = null,
)

internal object PriceTable {
    /** The day the figures below were checked against the public pages in [SOURCES]. */
    const val DATE = "2026-12-25"

    val SOURCES: Map<String, String> = mapOf(
        "anthropic" to "https://www.anthropic.com/pricing",
        "openai" to "https://openai.com/api/pricing/",
        "google" to "https://ai.google.dev/gemini-api/docs/pricing",
        "xai" to "https://docs.x.ai/docs/models",
        "mistral" to "https://mistral.ai/pricing#api-pricing",
    )

    /** The figures, dollars per million tokens. Provider and model are matched case-insensitively. */
    val ROWS: List<PriceRow> = listOf(
        PriceRow("anthropic", "claude-sonnet-4-5", 3.0, 0.30, 3.75, 15.0, "covered by your plan"),
        PriceRow("anthropic", "claude-opus-4-5", 15.0, 1.50, 18.75, 75.0, "covered by your plan"),
        PriceRow("openai", "gpt-5", 1.25, 0.125, null, 10.0, "covered by your plan"),
        PriceRow("openai", "gpt-5-mini", 0.25, 0.025, null, 2.0, "covered by your plan"),
        PriceRow("google", "gemini-2.5-pro", 1.25, 0.125, null, 10.0),
        PriceRow("xai", "grok-4", 3.0, null, null, 15.0, "covered by your plan"),
    )

    /** Providers that run on your own machine: no API price, so $0. */
    private val FREE_PROVIDERS = setOf("ollama", "llama.cpp", "lmstudio", "lm studio", "local", "vibe")

    /** The part after a table's model name that still names that model: a date suffix. */
    private val DATE_SUFFIX = Regex("""^(?:-?\d{8}|-\d{4}-\d{2}-\d{2}|@.+)$""")

    /** A model name that carries no provider of its own: the provider part of the reference decides. */
    fun forRef(ref: ModelRef): PriceRow? {
        val provider = ref.provider.trim().lowercase()
        if (provider in FREE_PROVIDERS) return PriceRow(ref.provider, ref.model, 0.0, 0.0, 0.0, 0.0, "free")
        val model = ref.model.trim().lowercase()
        return ROWS.firstOrNull { it.provider == provider && matches(it.model, model) }
    }

    /** The exact name, or the same name with a date suffix. A newer model is never priced by guesswork. */
    private fun matches(rowModel: String, model: String): Boolean =
        model == rowModel || (model.startsWith(rowModel) && DATE_SUFFIX.matches(model.removePrefix(rowModel)))

    /** The public price page for a provider, or null when the table does not name one. */
    fun sourceFor(provider: String): String? = SOURCES[provider.trim().lowercase()]
}

/** The four kinds of one reply's token cost, in dollars. */
internal data class KindDollars(val input: Double, val cachedInput: Double, val cacheWrite: Double, val output: Double) {
    val total: Double get() = input + cachedInput + cacheWrite + output
}

/** One row's priced kinds from the table, and whether every kind with tokens had a price (a kind with no tokens is $0). */
internal data class PricedKinds(val dollars: KindDollars, val allKnown: Boolean)

/** The four rates for one reply, null where no price is known. */
internal data class Rates(val input: Double?, val cachedInput: Double?, val cacheWrite: Double?, val output: Double?)

/** The table row for one reply's model, or null when the model is unknown. */
internal fun priceRowFor(row: UseRow): PriceRow? = PriceTable.forRef(ModelRef(row.store, row.provider, row.model))

/**
 * Prices one [UseRow] from the table. A kind with no tokens is $0 even when its price is missing; a kind with
 * tokens and no price is left out and makes [PricedKinds.allKnown] false. Null when the model is unknown.
 */
internal fun kindDollars(row: UseRow, price: PriceRow?): PricedKinds? {
    if (price == null) return null
    fun kind(tokens: Long, rate: Double?): Pair<Double, Boolean> = when {
        tokens <= 0L -> 0.0 to true
        rate == null -> 0.0 to false
        else -> tokens * rate / 1_000_000.0 to true
    }
    val (i, ik) = kind(row.input, price.input)
    val (c, ck) = kind(row.cacheRead, price.cachedInput)
    val (w, wk) = kind(row.cacheWrite, price.cacheWrite)
    val (o, ok) = kind(row.output + row.reasoning, price.output)
    return PricedKinds(KindDollars(i, c, w, o), ik && ck && wk && ok)
}

/**
 * One row's dollars under the one order: a price the user set, else the cost OpenCode recorded (when it recorded
 * one), else the table, else not known. [kinds] is null when the row has no kind breakdown (a recorded cost, or a
 * table price missing a kind); [partial] marks a counted row whose kinds are not all known.
 */
internal data class RowCost(val total: Double, val kinds: KindDollars?, val estimated: Boolean, val known: Boolean, val partial: Boolean)

internal fun rowCost(row: UseRow, settings: UseSettings): RowCost {
    settings.priceOf(row)?.let { p ->
        val r = p.rates(row)
        val k = KindDollars(
            row.input * (r.input ?: 0.0) / 1_000_000.0,
            row.cacheRead * (r.cachedInput ?: 0.0) / 1_000_000.0,
            row.cacheWrite * (r.cacheWrite ?: 0.0) / 1_000_000.0,
            (row.output + row.reasoning) * (r.output ?: 0.0) / 1_000_000.0,
        )
        return RowCost(k.total, k, estimated = true, known = true, partial = false)
    }
    if (row.cost > 0.0 && row.uncosted == 0L) return RowCost(row.cost, null, estimated = false, known = true, partial = false)
    val price = priceRowFor(row)
    val priced = kindDollars(row, price)
    if (priced != null) {
        return RowCost(
            priced.dollars.total,
            if (priced.allKnown) priced.dollars else null,
            estimated = price?.note != "free",
            known = true,
            partial = !priced.allKnown,
        )
    }
    return RowCost(0.0, null, estimated = false, known = false, partial = false)
}

/** The dollars of a set of rows in the one order, shared by the limit bar and the Usage line so the two agree. */
internal data class UseDollars(
    val total: Double,
    val kinds: KindDollars?,
    val estimated: Boolean,
    val known: Boolean,
    val missing: Boolean,
    val unpriced: List<String>,
)

internal fun useDollars(rows: List<UseRow>, settings: UseSettings): UseDollars {
    var total = 0.0
    var input = 0.0
    var cached = 0.0
    var write = 0.0
    var output = 0.0
    var any = false
    var estimated = false
    var kindsKnown = true
    var missing = false
    val unpriced = mutableListOf<String>()
    for (row in rows) {
        val c = rowCost(row, settings)
        if (!c.known) {
            if (row.tokens > 0) {
                unpriced += redactSecrets(row.model)
                missing = true
            }
            continue
        }
        any = true
        total += c.total
        if (c.estimated) estimated = true
        if (c.partial) missing = true
        val k = c.kinds
        if (k != null) {
            input += k.input
            cached += k.cachedInput
            write += k.cacheWrite
            output += k.output
        } else {
            kindsKnown = false
        }
    }
    return UseDollars(
        total = total,
        kinds = if (any && kindsKnown) KindDollars(input, cached, write, output) else null,
        estimated = estimated,
        known = any,
        missing = missing,
        unpriced = unpriced.distinct(),
    )
}

/** The dollars for one reply, or null when nothing prices it. A user-set price wins. */
internal fun dollarsFor(row: UseRow, settings: UseSettings): Double? =
    rowCost(row, settings).takeIf { it.known }?.total
