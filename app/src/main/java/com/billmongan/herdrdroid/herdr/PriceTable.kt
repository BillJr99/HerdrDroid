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

/** One row's priced kinds, and whether every kind with tokens had a price (a kind with no tokens is $0). */
internal data class PricedKinds(val dollars: KindDollars, val allKnown: Boolean)

/** The four rates for one reply, null where no price is known. */
internal data class Rates(val input: Double?, val cachedInput: Double?, val cacheWrite: Double?, val output: Double?)

/** The table row for one reply's model, or null when the model is unknown. */
internal fun priceRowFor(row: UseRow): PriceRow? = PriceTable.forRef(ModelRef(row.store, row.provider, row.model))

/**
 * Prices one [UseRow]. A price the user set wins. A kind with no tokens is $0 even when its price is missing;
 * a kind with tokens and no price is left out of the total and makes [PricedKinds.allKnown] false. Null only when
 * the model itself is unknown. Never a guess.
 */
internal fun kindDollars(row: UseRow, price: PriceRow?, settings: UseSettings = UseSettings()): PricedKinds? {
    val rates = settings.priceOf(row)?.rates(row)
        ?: price?.let { Rates(it.input, it.cachedInput, it.cacheWrite, it.output) }
        ?: return null
    fun kind(tokens: Long, rate: Double?): Pair<Double, Boolean> = when {
        tokens <= 0L -> 0.0 to true
        rate == null -> 0.0 to false
        else -> tokens * rate / 1_000_000.0 to true
    }
    val (i, ik) = kind(row.input, rates.input)
    val (c, ck) = kind(row.cacheRead, rates.cachedInput)
    val (w, wk) = kind(row.cacheWrite, rates.cacheWrite)
    val (o, ok) = kind(row.output + row.reasoning, rates.output)
    return PricedKinds(KindDollars(i, c, w, o), ik && ck && wk && ok)
}

/** The dollars for one reply, or null when the model is unknown. A user-set price wins. */
internal fun dollarsFor(row: UseRow, settings: UseSettings): Double? =
    kindDollars(row, priceRowFor(row), settings)?.dollars?.total

/** The four kinds and their total, for the Usage screen line. The flag is false when a kind had tokens and no price. */
internal fun kindDollarsFor(rows: List<UseRow>, settings: UseSettings): Pair<KindDollars, Boolean>? {
    var input = 0.0
    var cached = 0.0
    var write = 0.0
    var output = 0.0
    var any = false
    var allKnown = true
    for (row in rows) {
        val priced = kindDollars(row, priceRowFor(row), settings) ?: continue
        any = true
        input += priced.dollars.input
        cached += priced.dollars.cachedInput
        write += priced.dollars.cacheWrite
        output += priced.dollars.output
        if (!priced.allKnown) allKnown = false
    }
    return if (any) KindDollars(input, cached, write, output) to allKnown else null
}
